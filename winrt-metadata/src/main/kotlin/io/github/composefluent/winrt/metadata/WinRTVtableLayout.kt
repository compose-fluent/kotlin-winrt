package io.github.composefluent.winrt.metadata

/** Local ABI order for an interface. Required interfaces have their own vtables. */
class WinRTVtableLayout(type: WinRTTypeDefinition) {
    private val declaration = type.normalized()
    private val rows: Map<Int, Int>
    private val names: Map<String, Int>
    private val synthetic: Map<String, Int>
    val methodCount: Int

    init {
        val rowIds = mutableSetOf<Int>()
        val accessors = linkedMapOf<String, Int?>()
        fun accessor(name: String?, rowId: Int?) {
            // MethodDef is authoritative when the same accessor is represented twice.
            val row = name?.let { declaration.methods.firstOrNull { method -> method.name == it }?.methodRowId } ?: rowId
            if (row != null) rowIds.add(row)
            if (name != null) accessors[name] = row
        }
        for (property in declaration.properties) {
            accessor(property.getterMethodName, property.getterMethodRowId)
            accessor(property.setterMethodName, property.setterMethodRowId)
        }
        for (event in declaration.events) {
            accessor(event.addMethodName, event.addMethodRowId)
            accessor(event.removeMethodName, event.removeMethodRowId)
        }
        for (method in declaration.methods) method.methodRowId?.let(rowIds::add)
        rows = rowIds.sorted().withIndex().associate { it.value to it.index }

        // Normalized models can omit rows. Append accessors once, then methods in
        // normalized signature order. Two overloads must never share a COM slot.
        var next = rows.size
        val byName = accessors.mapValuesTo(mutableMapOf()) { (_, row) -> row?.let(rows::getValue) ?: next++ }
        synthetic = buildMap {
            for (method in declaration.methods) {
                val index = method.methodRowId?.let(rows::getValue) ?: run {
                    val offset = if (method.name in accessors) byName.getValue(method.name) else next++
                    put(method.signatureKey(), offset)
                    offset
                }
                byName.putIfAbsent(method.name, index)
            }
        }
        names = byName
        methodCount = next
    }

    fun accessorIndex(name: String?, rowId: Int?): Int? = name?.let(names::get) ?: rowId?.let(rows::get)

    private fun indexOf(method: WinRTMethodDefinition): Int =
        method.methodRowId?.let(rows::get)
            ?: synthetic.takeIf { it.isNotEmpty() }?.get(method.signatureKey())
            ?: names[method.name] ?: 0

    internal fun vmethodName(method: WinRTMethodDefinition): String = "${method.name}_${indexOf(method)}"

    internal fun descriptors(): List<WinRTMethodVtableDescriptor> = declaration.methods.map(::descriptor)

    fun descriptor(method: WinRTMethodDefinition): WinRTMethodVtableDescriptor {
        val index = indexOf(method)
        return WinRTMethodVtableDescriptor(
            ownerTypeName = declaration.qualifiedName,
            methodName = method.name,
            methodRowId = method.methodRowId,
            vmethodIndex = index,
            vmethodName = "${method.name}_$index",
            slotIndex = FIRST_METHOD_SLOT + index,
        )
    }

    companion object {
        const val FIRST_METHOD_SLOT = 6
    }
}
