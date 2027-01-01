@file:OptIn(InternalWinRTApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference

/** Cache only positive-form answers. Negated conditions may share their unique name. */
@InternalWinRTApi
object WinUIXamlApiInformation {
    private val iid = Guid("997439fe-f681-4a11-b416-c13a47e8ba36")
    private val answers = AtomicReference(emptyMap<String, Boolean>())

    fun evaluate(memberName: String, uniqueName: String, inverted: Boolean, parameters: Array<String>): Boolean {
        var snapshot = answers.load()
        snapshot[uniqueName]?.let { return it != inverted }
        // Activation may re-enter application code. Never hold a lock over a COM call.
        val result = query(memberName, parameters)
        while (!answers.compareAndSet(snapshot, snapshot + (uniqueName to result))) {
            snapshot = answers.load()
            snapshot[uniqueName]?.let { return it != inverted }
        }
        return result != inverted
    }

    // Windows.Foundation.Metadata.IApiInformationStatics, including both overloaded methods.
    private fun query(member: String, args: Array<String>): Boolean {
        val slot = when (member) {
            "IsTypePresent" -> 6
            "IsMethodPresent" -> if (args.size == 2) 7 else 8
            "IsEventPresent" -> 9
            "IsPropertyPresent" -> 10
            "IsReadOnlyPropertyPresent" -> 11
            "IsWriteablePropertyPresent" -> 12
            "IsEnumNamedValuePresent" -> 13
            "IsApiContractPresent" -> if (args.size == 2) 14 else 15
            else -> error("Unsupported XAML API query $member")
        }
        return ActivationFactory.get("Windows.Foundation.Metadata.ApiInformation", iid).use { factory ->
            HString.create(args.first()).use { type ->
                factory.comPtr.withCallPointer { pointer ->
                    RawAbiResultSupport.booleanResult { out ->
                        when (slot) {
                            6 -> ComVtableInvoker.invokeArgs(pointer, slot, type.handle, out)
                            14, 15 -> {
                                val kinds = List(args.size - 1) { ComAbiValueKind.Int16 }
                                val signature = ComMethodSignature(listOf(ComAbiValueKind.Pointer) + kinds + ComAbiValueKind.Pointer)
                                val words = LongArray(args.size + 1)
                                words[0] = type.handle.value
                                for (i in 1 until args.size) words[i] = args[i].toUShort().toLong()
                                words[args.size] = out.value
                                ComVtableInvoker.invokeGeneric(pointer, slot, signature, words)
                            }
                            else -> HString.create(args[1]).use { name ->
                                if (slot == 8) ComVtableInvoker.invokeArgs(pointer, slot, type.handle, name.handle, args[2].toUInt().toInt(), out)
                                else ComVtableInvoker.invokeArgs(pointer, slot, type.handle, name.handle, out)
                            }
                        }
                    }
                }
            }
        }
    }
}
