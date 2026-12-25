package io.github.composefluent.winrt.runtime

internal object WinRTDelegateAbiMarshaller {
    fun functionSignature(descriptor: WinRTDelegateDescriptor): ComMethodSignature =
        ComMethodSignature(buildList {
            descriptor.parameterKinds.forEachIndexed { index, kind ->
                if (kind == WinRTDelegateValueKind.UINT8_ARRAY) add(ComAbiValueKind.Int32)
                add(abiKindFor(kind, descriptor.parameterStructAdapter(index)))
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

        return decodeArgumentList(parameterKinds, abiArguments)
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
    fun decodeInvocationArguments(
        descriptor: WinRTDelegateDescriptor,
        rawArguments: List<Any?>,
        reuse: Boolean,
    ): List<Any?> =
        decodeDeclaredArguments(descriptor, rawArguments, descriptor.functionSignature.explicitParameterKinds.size, reuse)

    private fun decodeDeclaredArguments(
        descriptor: WinRTDelegateDescriptor,
        abiArguments: List<Any?>,
        expectedSize: Int,
        reuse: Boolean = false,
    ): List<Any?> {
        require(abiArguments.size == expectedSize) {
            "ABI argument count ${abiArguments.size} must match delegate ABI parameter count $expectedSize."
        }

        return decodeArgumentList(descriptor.parameterKinds, abiArguments, descriptor, reuse)
    }

    fun hasFixedPair(kinds: List<WinRTDelegateValueKind>): Boolean =
        arrayViewType.isInstance(kinds) && kinds.size == 2

    // Each callback can retain its own read-only list across reentrant calls.
    class ArgumentPair(private val first: Any?, private val second: Any?) : AbstractList<Any?>(), RandomAccess {
        override val size: Int get() = 2

        override fun get(index: Int): Any? = when (index) {
            0 -> first
            1 -> second
            else -> throw IndexOutOfBoundsException(index.toString())
        }
    }

    // A fixed array view can still change its elements during a reentrant first projection.
    fun decodeIndirectPair(descriptor: WinRTDelegateDescriptor, first: RawAddress, second: RawAddress): List<Any?> {
        fun decode(index: Int, value: RawAddress): Any? {
            val kind = descriptor.parameterKinds[index]
            if (kind == WinRTDelegateValueKind.UINT8_ARRAY) {
                // A changed descriptor must fail at the same read as the boxed decoder.
                val words = arrayListOf(first, second)
                return decodeUInt8Array(words[index], words[index + 1])
            }
            return decodePointer(kind, value, descriptor.parameterStructAdapter(index))
        }
        return ArgumentPair(decode(0, first), decode(1, second))
    }

    fun decodePointerArguments(descriptor: WinRTDelegateDescriptor, pointer: RawAddress): List<Any?> =
        decodeArgumentList(descriptor.parameterKinds, null, descriptor, reuse = true, pointer = pointer)

    private fun decodePointer(kind: WinRTDelegateValueKind, value: RawAddress, adapter: NativeStructAdapter<*>?): Any? =
        when (kind) {
            WinRTDelegateValueKind.OBJECT -> WinRTObjectMarshaller.fromAbi(value)
            WinRTDelegateValueKind.GUID -> PlatformAbi.readGuid(value)
            WinRTDelegateValueKind.STRUCT -> adapter?.readProjected(value) ?: value
            else -> decodeArgument(kind, value, adapter)
        }

    internal fun decodeRawWordArgument(
        kind: WinRTDelegateValueKind,
        word: Long,
        adapter: NativeStructAdapter<*>? = null,
    ): Any? =
        when (kind) {
            WinRTDelegateValueKind.OBJECT -> WinRTObjectMarshaller.fromAbi(RawAddress(word))
            WinRTDelegateValueKind.HSTRING,
            WinRTDelegateValueKind.IUNKNOWN,
            WinRTDelegateValueKind.IINSPECTABLE -> decodeArgument(kind, RawAddress(word), adapter)
            WinRTDelegateValueKind.UNIT -> Unit
            WinRTDelegateValueKind.GUID,
            WinRTDelegateValueKind.STRUCT,
            WinRTDelegateValueKind.UINT8_ARRAY -> error("Delegate kind $kind does not have a single raw-word callback carrier.")
            else -> checkNotNull(kind.scalarReader).fromBits(word)
        }

    fun encodeArgumentsLease(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
    ): EncodedDelegateArguments {
        require(descriptor.parameterKinds.size == arguments.size) {
            "ABI argument count ${arguments.size} must match delegate parameter count ${descriptor.parameterKinds.size}."
        }
        val values = ArrayList<Any?>(descriptor.functionSignature.explicitParameterKinds.size)
        val lease = EncodedDelegateArguments(arguments.size, values)
        return ComWrappersSupport.withProjectionFailureCleanup(lease) {
            forEachEncodedArgument(descriptor, arguments, lease, emitAddress = { values.add(it) }) { values.add(it) }
            lease
        }
    }

    // Only the synchronous path may borrow per-thread frames. The independent
    // lease above can escape this stack and therefore owns its backing storage.
    inline fun <R> withArgumentWords(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        hasResultSlot: Boolean,
        crossinline call: (LongArray) -> R,
    ): R {
        try {
            val owned = if (descriptor.mayOwnArguments) EncodedDelegateArguments(arguments.size) else null
            return owned.use { call(encodeArgumentWords(descriptor, arguments, hasResultSlot, it)) }
        } finally {
            // Keep borrowed wrappers alive through call failure and argument cleanup.
            winRTKeepAlive(arguments)
        }
    }

    private fun encodeArgumentWords(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        hasResultSlot: Boolean,
        cleanup: EncodedDelegateArguments?,
    ): LongArray {
        val kinds = descriptor.functionSignature.explicitParameterKinds
        val words = LongArray(kinds.size)
        var index = 0
        forEachEncodedArgument(descriptor, arguments, cleanup, emitAddress = { address ->
            // Pointer and struct words both carry an address. If the parameter list
            // changed after the signature was closed, retain the dynamic type check.
            val kind = kinds[index]
            words[index] = if (kind === ComAbiValueKind.Pointer || kind is ComAbiValueKind.Struct) {
                ComAbiWord.pointer(address)
            } else ComAbiWord.fromDynamic(kind, address)
            index++
        }) { value ->
            words[index] = ComAbiWord.fromDynamic(kinds[index], value)
            index++
        }
        val arity = if (hasResultSlot) index + 1 else index
        require(arity == words.size) { "ABI argument count $arity must match COM signature arity ${words.size}." }
        return words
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

    fun allocateReturnOut(descriptor: WinRTDelegateDescriptor, scope: NativeScope): RawAddress =
        when (descriptor.returnKind) {
            WinRTDelegateValueKind.UNIT -> RawAddress.Null
            WinRTDelegateValueKind.GUID -> PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            WinRTDelegateValueKind.STRUCT -> descriptor.requireReturnStructAdapter().layout.let {
                PlatformAbi.allocateBytes(scope, it.sizeBytes, it.alignmentBytes)
            }
            else -> PlatformAbi.allocateInt64Slot(scope)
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
            WinRTDelegateValueKind.INT8 -> PlatformAbi.writeInt8(resultOut, int8Carrier(value, outbound = true))
            WinRTDelegateValueKind.UINT8 -> PlatformAbi.writeInt8(resultOut, uint8Carrier(value, outbound = true))
            WinRTDelegateValueKind.INT16 -> PlatformAbi.writeInt16(resultOut, int16Carrier(value, outbound = true))
            WinRTDelegateValueKind.UINT16 -> PlatformAbi.writeInt16(resultOut, uint16Carrier(value, outbound = true))
            WinRTDelegateValueKind.INT32 -> PlatformAbi.writeInt32(resultOut, int32Carrier(value, outbound = true))
            WinRTDelegateValueKind.UINT32 -> PlatformAbi.writeInt32(resultOut, uint32Carrier(value, outbound = true))
            WinRTDelegateValueKind.INT64 -> PlatformAbi.writeInt64(resultOut, int64Carrier(value, outbound = true))
            WinRTDelegateValueKind.UINT64 -> PlatformAbi.writeInt64(resultOut, uint64Carrier(value, outbound = true))
            WinRTDelegateValueKind.FLOAT -> PlatformAbi.writeFloat(resultOut, floatCarrier(value, outbound = true))
            WinRTDelegateValueKind.DOUBLE -> PlatformAbi.writeDouble(resultOut, doubleCarrier(value, outbound = true))
            WinRTDelegateValueKind.CHAR16 -> PlatformAbi.writeInt16(resultOut, char16Carrier(value, outbound = true))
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
            WinRTDelegateValueKind.INT8 -> int8Carrier(abiValue, outbound = false)
            WinRTDelegateValueKind.UINT8 -> uint8Carrier(abiValue, outbound = false).toUByte()
            WinRTDelegateValueKind.INT16 -> int16Carrier(abiValue, outbound = false)
            WinRTDelegateValueKind.UINT16 -> uint16Carrier(abiValue, outbound = false).toUShort()
            WinRTDelegateValueKind.INT32 -> int32Carrier(abiValue, outbound = false)
            WinRTDelegateValueKind.UINT32 -> uint32Carrier(abiValue, outbound = false).toUInt()
            WinRTDelegateValueKind.INT64 -> int64Carrier(abiValue, outbound = false)
            WinRTDelegateValueKind.UINT64 -> uint64Carrier(abiValue, outbound = false).toULong()
            WinRTDelegateValueKind.FLOAT -> floatCarrier(abiValue, outbound = false)
            WinRTDelegateValueKind.DOUBLE -> doubleCarrier(abiValue, outbound = false)
            WinRTDelegateValueKind.CHAR16 -> char16Carrier(abiValue, outbound = false).toInt().toChar()
            WinRTDelegateValueKind.GUID -> decodeGuid(abiValue)
            WinRTDelegateValueKind.STRUCT -> decodeStruct(abiValue, adapter)
            WinRTDelegateValueKind.UINT8_ARRAY -> error("UINT8_ARRAY argument decode requires length and data ABI arguments.")
            WinRTDelegateValueKind.HSTRING -> decodeHString(abiValue)
        }

    private fun encodeScalarArgument(kind: WinRTDelegateValueKind, abiValue: Any?): Any =
        when (kind) {
            WinRTDelegateValueKind.BOOLEAN -> encodeBoolean(abiValue)
            WinRTDelegateValueKind.INT8 -> int8Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.UINT8 -> uint8Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.INT16 -> int16Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.UINT16 -> uint16Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.INT32 -> int32Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.UINT32 -> uint32Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.INT64 -> int64Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.UINT64 -> uint64Carrier(abiValue, outbound = true)
            WinRTDelegateValueKind.FLOAT -> floatCarrier(abiValue, outbound = true)
            WinRTDelegateValueKind.DOUBLE -> doubleCarrier(abiValue, outbound = true)
            WinRTDelegateValueKind.CHAR16 -> char16Carrier(abiValue, outbound = true)
            else -> error("Expected a scalar delegate argument, got $kind.")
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

    private fun decodeHString(abiValue: Any?): String? = when (abiValue) {
        null -> null
        is String -> abiValue
        is HString -> abiValue.toKString()
        is ReferencedHString -> abiValue.toKString()
        is RawAddress ->
            if (PlatformAbi.isNull(abiValue)) {
                null
            } else {
                NativeStringMarshaller.fromAbi(abiValue)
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

    private fun encodeObject(abiValue: Any?, cleanup: EncodedDelegateArguments): RawAddress {
        if (abiValue == null) return RawAddress.Null
        if (cleanup.scoped && abiValue is ComObjectReference && abiValue !is WinRTProjectedDelegate) {
            val copy = abiValue.copyScopedInspectableInput()
            cleanup += copy
            return copy.pointerForCurrentContext().asRawAddress()
        }
        if (cleanup.scoped) {
            return WinRTObjectMarshaller.handOffCallInput(abiValue) { input, owner ->
                cleanup += owner
                input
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

    private fun borrowInterfaceArgument(kind: WinRTDelegateValueKind, value: Any?): RawAddress = when (value) {
        null -> RawAddress.Null
        is ComObjectReference -> value.pointer.asRawAddress()
        is IWinRTObject -> value.nativeObject.pointer.asRawAddress()
        is RawAddress -> value
        is RawComPtr -> value.asRawAddress()
        else -> {
            val type = if (kind == WinRTDelegateValueKind.IUNKNOWN) "unknown" else "inspectable"
            error("Unsupported outbound ABI $type reference argument: ${value::class.qualifiedName}")
        }
    }

    private fun encodeBoolean(abiValue: Any?): Byte = when (abiValue) {
        is Boolean -> if (abiValue) 1.toByte() else 0.toByte()
        is Byte -> abiValue
        is Int -> if (abiValue != 0) 1.toByte() else 0.toByte()
        else -> error("Unsupported outbound ABI boolean argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    // Inbound and outbound dynamic values accept the same numeric carriers.
    // Only conversion errors need to distinguish the direction.
    private fun unsupportedScalar(value: Any?, type: String, outbound: Boolean): Nothing {
        val direction = if (outbound) "outbound ABI" else "ABI"
        error("Unsupported $direction $type argument: ${value?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun int8Carrier(abiValue: Any?, outbound: Boolean): Byte = when (abiValue) {
        is Byte -> abiValue
        is Int -> abiValue.toByte()
        else -> unsupportedScalar(abiValue, "int8", outbound)
    }

    private fun uint8Carrier(abiValue: Any?, outbound: Boolean): Byte = when (abiValue) {
        is UByte -> abiValue.toByte()
        is Byte -> abiValue
        is Int -> abiValue.toByte()
        else -> unsupportedScalar(abiValue, "uint8", outbound)
    }

    private fun int16Carrier(abiValue: Any?, outbound: Boolean): Short = when (abiValue) {
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> unsupportedScalar(abiValue, "int16", outbound)
    }

    private fun uint16Carrier(abiValue: Any?, outbound: Boolean): Short = when (abiValue) {
        is UShort -> abiValue.toShort()
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> unsupportedScalar(abiValue, "uint16", outbound)
    }

    private fun int32Carrier(abiValue: Any?, outbound: Boolean): Int = when (abiValue) {
        is Int -> abiValue
        is Long -> abiValue.toInt()
        else -> unsupportedScalar(abiValue, "int32", outbound)
    }

    private fun uint32Carrier(abiValue: Any?, outbound: Boolean): Int = when (abiValue) {
        is UInt -> abiValue.toInt()
        is Int -> abiValue
        is Long -> abiValue.toInt()
        else -> unsupportedScalar(abiValue, "uint32", outbound)
    }

    private fun int64Carrier(abiValue: Any?, outbound: Boolean): Long = when (abiValue) {
        is Long -> abiValue
        is Int -> abiValue.toLong()
        else -> unsupportedScalar(abiValue, "int64", outbound)
    }

    private fun uint64Carrier(abiValue: Any?, outbound: Boolean): Long = when (abiValue) {
        is ULong -> abiValue.toLong()
        is Long -> abiValue
        is Int -> abiValue.toLong()
        else -> unsupportedScalar(abiValue, "uint64", outbound)
    }

    private fun floatCarrier(abiValue: Any?, outbound: Boolean): Float = when (abiValue) {
        is Float -> abiValue
        is Double -> abiValue.toFloat()
        else -> unsupportedScalar(abiValue, "float", outbound)
    }

    private fun doubleCarrier(abiValue: Any?, outbound: Boolean): Double = when (abiValue) {
        is Double -> abiValue
        is Float -> abiValue.toDouble()
        else -> unsupportedScalar(abiValue, "double", outbound)
    }

    private fun char16Carrier(abiValue: Any?, outbound: Boolean): Short = when (abiValue) {
        is Char -> abiValue.code.toShort()
        is Short -> abiValue
        is Int -> abiValue.toShort()
        else -> unsupportedScalar(abiValue, "char16", outbound)
    }

    private fun encodeGuid(abiValue: Any?): Guid = when (abiValue) {
        is Guid -> abiValue
        is RawAddress -> PlatformAbi.readGuid(abiValue)
        else -> error("Unsupported outbound ABI GUID value: ${abiValue?.let { it::class.qualifiedName } ?: "null"}")
    }

    private fun encodeGuidArgument(
        abiValue: Any?,
        cleanup: EncodedDelegateArguments?,
    ): RawAddress = when (abiValue) {
        is RawAddress -> abiValue
        else -> {
            check(cleanup != null) {
                "Unsupported outbound ABI GUID argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}"
            }
            val destination = cleanup.allocate(Guid.BYTE_SIZE.toLong(), Long.SIZE_BYTES.toLong())
            PlatformAbi.writeGuid(destination, encodeGuid(abiValue))
            destination
        }
    }

    private fun encodeStructArgument(
        abiValue: Any?,
        cleanup: EncodedDelegateArguments?,
        adapter: NativeStructAdapter<*>?,
    ): RawAddress = when (abiValue) {
        is RawAddress -> abiValue
        else -> {
            val structAdapter = adapter ?: error("Outbound ABI struct argument requires a NativeStructAdapter.")
            check(cleanup != null) {
                "Unsupported outbound ABI struct argument: ${abiValue?.let { it::class.qualifiedName } ?: "null"}"
            }
            cleanup.writeStruct(abiValue, structAdapter)
        }
    }

    private fun encodeHStringArgument(
        abiValue: Any?,
        cleanup: EncodedDelegateArguments?,
    ): RawAddress = when (abiValue) {
        null -> PlatformAbi.nullPointer
        is RawAddress -> abiValue
        is HString -> abiValue.handle
        is ReferencedHString -> abiValue.handle
        is String -> {
            check(cleanup != null) {
                "Unsupported outbound ABI HSTRING argument: ${abiValue::class.qualifiedName}"
            }
            when {
                abiValue.isEmpty() -> RawAddress.Null
                cleanup.scoped -> acquireInitializedNativeHStringReferenceFrame(abiValue).also { cleanup += it }.handle
                else -> HString.create(abiValue).also { cleanup += it }.handle
            }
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

            WinRTDelegateValueKind.BOOLEAN,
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

            WinRTDelegateValueKind.INT64,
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

    private fun expectedAbiArgumentCount(parameterKinds: List<WinRTDelegateValueKind>): Int =
        parameterKinds.sumOf { kind -> if (kind == WinRTDelegateValueKind.UINT8_ARRAY) 2 else 1 }

    // A raw callback has a single pointer in place of the input list. Keep
    // descriptor reads interleaved with conversion for reentrant projections.
    private fun decodeArgumentList(
        parameterKinds: List<WinRTDelegateValueKind>,
        abiArguments: List<Any?>?,
        descriptor: WinRTDelegateDescriptor? = null,
        reuse: Boolean = false,
        pointer: RawAddress = RawAddress.Null,
    ): List<Any?> {
        if (parameterKinds.isEmpty()) return emptyList()
        val count = parameterKinds.size
        // Only a fixed-size stdlib view guarantees we will replace every raw slot.
        val inPlace = if (reuse && count >= 2 && abiArguments != null && count == abiArguments.size &&
            abiArguments is ArrayList<Any?> && arrayViewType.isInstance(parameterKinds)
        ) abiArguments else null
        var decoded = inPlace ?: if (reuse && count == 1) null else ArrayList<Any?>(count)
        var first: Any? = null
        var abiIndex = 0
        val kinds = if (inPlace != null) null else parameterKinds.iterator()
        var parameterIndex = 0
        while (if (kinds == null) parameterIndex < count else kinds.hasNext()) {
            val kind = if (kinds == null) parameterKinds[parameterIndex] else kinds.next()
            val value = if (kind == WinRTDelegateValueKind.UINT8_ARRAY) {
                val words = abiArguments ?: singleValueList(pointer)
                decodeUInt8Array(words[abiIndex], words[abiIndex + 1])
            } else {
                val type = descriptor?.parameterTypeHandles?.getOrNull(parameterIndex)
                if (abiArguments == null) {
                    // A descriptor that grew after template creation still checks the index.
                    val raw = if (abiIndex == 0) pointer else singleValueList(pointer)[abiIndex]
                    if (type == null) decodePointer(kind, raw, descriptor?.parameterStructAdapter(parameterIndex))
                    else ComWrappersSupport.createRcwForComObject(raw, type)
                } else if (type == null) {
                    decodeArgument(kind, abiArguments[abiIndex], descriptor?.parameterStructAdapter(parameterIndex))
                } else {
                    // A borrowed callback argument keeps its declared projection type.
                    val raw = WinRTDelegateBridge.borrowedInterfaceAbi(abiArguments[abiIndex])
                    ComWrappersSupport.createRcwForComObject(raw, type)
                }
            }
            // Custom descriptor lists can report one element and yield another count.
            // Keep the iterator contract even when the first value is null.
            when {
                decoded == null -> if (parameterIndex == 0) first = value else decoded = arrayListOf(first, value)
                inPlace != null -> inPlace[parameterIndex] = value
                else -> decoded.add(value)
            }
            abiIndex += if (kind == WinRTDelegateValueKind.UINT8_ARRAY) 2 else 1
            parameterIndex++
        }
        return decoded ?: if (parameterIndex == 0) emptyList() else singleValueList(first)
    }

    private val arrayViewType = arrayOf<Any?>(null, null).asList()::class

    private inline fun forEachEncodedArgument(
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        cleanup: EncodedDelegateArguments?,
        emitAddress: (RawAddress) -> Unit,
        emit: (Any?) -> Unit,
    ) {
        val parameterKinds = descriptor.parameterKinds
        // Only stdlib array views have the fixed indexing contract we need here.
        // A custom list can observe iterator order even when it is RandomAccess.
        val indexed = arrayViewType.isInstance(arguments) && arrayViewType.isInstance(parameterKinds) &&
            arguments.size == parameterKinds.size
        val input = if (indexed) null else arguments.iterator()
        val kinds = if (indexed) null else parameterKinds.iterator()
        var next = 0
        while (if (kinds == null) next < parameterKinds.size else kinds.hasNext()) {
            val index = next++
            val kind = if (kinds == null) parameterKinds[index] else kinds.next()
            val value = if (input == null) arguments[index] else input.next()
            if (kind == WinRTDelegateValueKind.UINT8_ARRAY) {
                withUInt8ArrayArgument(value, checkNotNull(cleanup)) { length, data ->
                    emit(length)
                    emitAddress(data)
                }
                continue
            }
            val adapter = descriptor.parameterStructAdapter(index)
            val address = when (kind) {
                WinRTDelegateValueKind.UNIT -> error("UNIT is not a valid ABI parameter kind.")
                WinRTDelegateValueKind.OBJECT -> encodeObject(value, checkNotNull(cleanup))
                WinRTDelegateValueKind.IUNKNOWN,
                WinRTDelegateValueKind.IINSPECTABLE -> borrowInterfaceArgument(kind, value)
                WinRTDelegateValueKind.GUID -> encodeGuidArgument(value, cleanup)
                WinRTDelegateValueKind.STRUCT -> encodeStructArgument(value, cleanup, adapter)
                WinRTDelegateValueKind.HSTRING -> encodeHStringArgument(value, cleanup)
                else -> {
                    emit(encodeScalarArgument(kind, value))
                    continue
                }
            }
            emitAddress(address)
        }
    }

    private fun decodeUInt8Array(lengthAbi: Any?, dataAbi: Any?): Array<UByte> {
        val length = int32Carrier(lengthAbi, outbound = false)
        val data = dataAbi as? RawAddress
            ?: error("Unsupported ABI UInt8 array data argument: ${dataAbi?.let { it::class.qualifiedName } ?: "null"}")
        if (PlatformAbi.isNull(data)) return emptyArray()
        require(length >= 0) { "Negative UInt8 array length: $length" }
        return WinRTAbiArray.readUInt8Array(length, data)
    }

    private inline fun withUInt8ArrayArgument(
        value: Any?, cleanup: EncodedDelegateArguments, emit: (Int, RawAddress) -> Unit,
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

// A declared parameter contributes at most one owner, even for a two-word array.
internal class EncodedDelegateArguments(
    private val capacity: Int,
    private val encodedValues: List<Any?>? = null,
) : AutoCloseable {
    // Only the independent lease carries a list. Synchronous calls write into ABI words.
    val scoped: Boolean get() = encodedValues == null
    val values: List<Any?> get() = encodedValues.orEmpty()

    // Most calls own at most one input. Allocate the remaining slots only on demand.
    private var first: AutoCloseable? = null
    private var rest: Array<AutoCloseable?>? = null
    private var size = 0

    operator fun plusAssign(value: AutoCloseable) {
        // On a failed write, release the new owner and leave the registered prefix intact.
        ComWrappersSupport.withProjectionFailureCleanup(owner = value) {
            if (size >= capacity) throw IndexOutOfBoundsException(size.toString())
            if (size == 1 && rest == null) rest = arrayOfNulls(capacity - 1)
            setOwner(size, value)
        }
        size++
    }

    private fun ownerAt(index: Int): AutoCloseable =
        checkNotNull(if (index == 0) first else checkNotNull(rest)[index - 1])

    private fun setOwner(index: Int, value: AutoCloseable?) {
        if (index == 0) first = value else checkNotNull(rest)[index - 1] = value
    }

    fun writeStruct(value: Any?, adapter: NativeStructAdapter<*>): RawAddress {
        val layout = adapter.layout
        val destination = allocate(layout.sizeBytes, layout.alignmentBytes)
        val index = size - 1
        val storage = ownerAt(index)
        // Before the write commits only the storage is ours. On success the same
        // slot disposes initialized fields before giving the storage back.
        val initialized = AutoCloseable { storage.use { adapter.disposeAbi(destination) } }
        adapter.writeProjected(value, destination)
        setOwner(index, initialized)
        return destination
    }

    fun allocate(size: Long, alignment: Long): RawAddress {
        if (scoped) return acquireNativeStructScratchFrame(size, alignment).also { this += it }.pointer
        val scope = PlatformAbi.confinedScope()
        this += scope
        return PlatformAbi.allocateBytes(scope, size, alignment)
    }

    override fun close() {
        var failure: Throwable? = null
        while (size > 0) {
            val index = --size
            val item = ownerAt(index)
            setOwner(index, null)
            failure = failure.attemptRelease { item.close() }
        }
        if (failure != null) throw failure
    }
}
