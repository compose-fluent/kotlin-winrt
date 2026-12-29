package io.github.composefluent.winrt.runtime

/**
 * CsWinRT write_reference_impl transfers one reference to the delegate. Its prepared
 * template fixes the primary interface, so the ordinary ABI path needs no managed callback.
 */
internal fun buildManagedComDelegateReferenceValueStub(fallbackAddress: Long): ByteArray {
    val tableSlotOffset = managedComQueryInterfaceTableSlot * Long.SIZE_BYTES
    val counterSlotOffset = managedComReferenceCounterSlot * Long.SIZE_BYTES
    val tableEntriesOffset = managedComQueryInterfaceTableEntriesWord * Long.SIZE_BYTES
    val tableObjectBaseOffset = managedComQueryInterfaceTableObjectBaseWord * Long.SIZE_BYTES
    require(tableSlotOffset in 0..Byte.MAX_VALUE)
    require(counterSlotOffset in 0..Byte.MAX_VALUE)
    require(tableEntriesOffset in 0..Byte.MAX_VALUE)
    require(tableObjectBaseOffset in 0..Byte.MAX_VALUE)

    return Win64ManagedComCodeBuilder().apply {
        emit(0x48, 0x85, 0xC9) // test rcx, rcx
        jumpIf(0x84, ManagedComCodeLabel.Fallback)
        emit(0x48, 0x85, 0xD2) // test rdx, rdx
        jumpIf(0x84, ManagedComCodeLabel.Fallback)
        emit(0x4C, 0x8B, 0x49, tableSlotOffset) // mov r9, [rcx + table slot]
        emit(0x4D, 0x85, 0xC9) // test r9, r9
        jumpIf(0x84, ManagedComCodeLabel.Fallback)
        // ManagedCcwShape places IUnknown first, mapped to the primary offset.
        // The ABI caller owns the storage while this entry acquires the returned reference.
        emit(0x4D, 0x8B, 0x49, tableEntriesOffset) // mov r9, [r9 + entries pointer]
        emit(0x49, 0x89, 0xD0) // mov r8, rdx (Value out pointer)
        emitManagedComQueryInterfaceResult(counterSlotOffset, tableSlotOffset, tableObjectBaseOffset)

        mark(ManagedComCodeLabel.Fallback)
        emit(0x48, 0xB8) // mov rax, fallbackAddress
        emitInt64(fallbackAddress)
        emit(0xFF, 0xE0) // jmp rax
    }.build()
}

private enum class ManagedComCodeLabel {
    ReferenceLoop,
    Fallback,
}

private class Win64ManagedComCodeBuilder {
    private val code = mutableListOf<Byte>()
    private val labels = mutableMapOf<ManagedComCodeLabel, Int>()
    private val relativePatches = mutableListOf<Pair<Int, ManagedComCodeLabel>>()

    fun emit(vararg values: Int) {
        values.forEach { value -> code.add(value.toByte()) }
    }

    fun emitInt32(value: Int) {
        repeat(Int.SIZE_BYTES) { shift ->
            code.add((value ushr (shift * Byte.SIZE_BITS)).toByte())
        }
    }

    fun emitInt64(value: Long) {
        repeat(Long.SIZE_BYTES) { shift ->
            code.add((value ushr (shift * Byte.SIZE_BITS)).toByte())
        }
    }

    // The caller selects a prepared QI entry in r9 and an out pointer in r8.
    // Preserve rcx/rdx so every rejected state can tail-call its original ABI fallback.
    fun emitManagedComQueryInterfaceResult(
        counterSlotOffset: Int,
        tableSlotOffset: Int,
        tableObjectBaseOffset: Int,
    ) {
        emit(0x4C, 0x8B, 0x59, counterSlotOffset) // mov r11, [rcx + counter slot]
        emit(0x4D, 0x85, 0xDB) // test r11, r11
        jumpIf(0x84, ManagedComCodeLabel.Fallback)

        mark(ManagedComCodeLabel.ReferenceLoop)
        emit(0x49, 0x8B, 0x03) // mov rax, [r11]
        emitManagedComReferenceCountMinimumCheck(managedComAddRefFastPathMinimumCount)
        emit(0x3D)
        emitInt32(Int.MAX_VALUE) // cmp low reference count, Int.MAX_VALUE
        jumpIf(0x84, ManagedComCodeLabel.Fallback)
        emit(0x4C, 0x8D, 0x50, 0x01) // lea r10, [rax + 1]
        emit(0xF0, 0x4D, 0x0F, 0xB1, 0x13) // lock cmpxchg [r11], r10
        jumpIf(0x85, ManagedComCodeLabel.ReferenceLoop)
        emit(0x49, 0x8B, 0x41, Long.SIZE_BYTES * 2) // mov rax, [r9 + relative target offset]
        emit(0x4C, 0x8B, 0x51, tableSlotOffset) // mov r10, [rcx + table slot]
        emit(0x49, 0x03, 0x42, tableObjectBaseOffset) // add rax, [r10 + instance base]
        emit(0x49, 0x89, 0x00) // mov [r8], rax
        emit(0x31, 0xC0) // xor eax, eax (S_OK)
        emit(0xC3) // ret
    }

    fun emitManagedComReferenceCountMinimumCheck(minimumCurrentCount: Int) {
        require(minimumCurrentCount in 1..Byte.MAX_VALUE)
        // A borrow-ready cache state relies on the projected argument as its managed root, so
        // its low COM count may be one lower than an ordinary pinned state. The high marker makes
        // the following full-width comparison accept only that explicitly borrow-ready state.
        emit(0x83, 0xF8, minimumCurrentCount - 1) // cmp eax, borrow-ready minimum count
        jumpIf(0x8C, ManagedComCodeLabel.Fallback)
        emit(0x48, 0x83, 0xF8, minimumCurrentCount) // cmp rax, ordinary minimum count
        jumpIf(0x8C, ManagedComCodeLabel.Fallback)
    }

    fun mark(label: ManagedComCodeLabel) {
        check(labels.put(label, code.size) == null) { "Duplicate managed COM code label $label." }
    }

    fun jumpIf(conditionOpcode: Int, label: ManagedComCodeLabel) {
        emit(0x0F, conditionOpcode)
        emitRelativePatch(label)
    }

    fun build(): ByteArray {
        val result = code.toByteArray()
        relativePatches.forEach { (offset, label) ->
            val target = labels[label] ?: error("Missing managed COM code label $label.")
            val displacement = target - (offset + Int.SIZE_BYTES)
            repeat(Int.SIZE_BYTES) { shift ->
                result[offset + shift] = (displacement ushr (shift * Byte.SIZE_BITS)).toByte()
            }
        }
        return result
    }

    private fun emitRelativePatch(label: ManagedComCodeLabel) {
        relativePatches += code.size to label
        emitInt32(0)
    }
}
