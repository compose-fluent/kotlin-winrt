package io.github.composefluent.winrt.runtime

/**
 * Runtime-side IBindable* IIDs corresponding to `.cswinrt/src/WinRT.Runtime/Projections/Bindable.net5.cs`.
 */
@InternalWinRTApi
object WinRTBindableInterfaceIds {
    val IBindableIterable: Guid = Guid("036D2C08-DF29-41AF-8AA2-D774BE62BA6F")
    val IBindableIterator: Guid = Guid("6A1D6C07-076D-49F2-8314-F52C9C9A8331")
    val IBindableVector: Guid = Guid("393DE7DE-6FD0-4C0D-BB71-47244A113E93")
    val IBindableVectorView: Guid = Guid("346DD6E7-976E-4BC3-815D-ECE243BC0F33")
}
