package io.github.composefluent.winrt.consumer.reader

import io.github.composefluent.winrt.runtime.IID
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.RawComPtr
import io.github.composefluent.winrt.runtime.WinRTTypeRegistry
import windows.foundation.Uri
import windows.media.core.MediaSource
import windows.security.cryptography.certificates.ChainValidationResult
import windows.web.http.filters.HttpBaseProtocolFilter

fun checkVector(filter: HttpBaseProtocolFilter) {
    val registered = checkNotNull(WinRTTypeRegistry.findByName("Windows.Web.Http.Filters.HttpBaseProtocolFilter"))
    check(registered.kClass == filter::class)
    check(registered === WinRTTypeRegistry.findByClass(HttpBaseProtocolFilter::class))
    // Exercise the real SDK vector on a new, unconnected filter. No request is sent.
    val errors = checkNotNull(filter.ignorableServerCertificateErrors)
    check(errors.isEmpty())
    errors.add(ChainValidationResult.Untrusted)
    check(checkNotNull(filter.ignorableServerCertificateErrors).size == 1)
    check(errors[0] == ChainValidationResult.Untrusted)
    errors.add(ChainValidationResult.Expired)
    errors.add(ChainValidationResult.IncompleteChain)
    errors.add(ChainValidationResult.InvalidName)
    check(errors.size == 4)
    check(errors[0] == ChainValidationResult.Untrusted)
    check(errors[1] == ChainValidationResult.Expired)
    check(errors[2] == ChainValidationResult.IncompleteChain)
    check(errors[3] == ChainValidationResult.InvalidName)
    errors.clear()
    check(errors.isEmpty())
    check(registered === WinRTTypeRegistry.findByClass(HttpBaseProtocolFilter::class))
}

fun checkSource(uri: Uri, takeOwnership: ((RawComPtr, Long) -> Unit)? = null) {
    val source = checkNotNull(MediaSource.createFromUri(uri))
    var exported: RawComPtr? = null
    val identity = try {
        source.nativeObject.use { current ->
            check(WinRTTypeRegistry.findByName("Windows.Foundation.Uri")?.kClass == uri::class)
            check(WinRTTypeRegistry.findByName("Windows.Media.Core.MediaSource")?.kClass == source::class)
            current.queryInterface(IID.IUnknown).getOrThrow().use { unknown ->
                check(current.sameIdentity(unknown))
                exported = current.acquireOwnedPointer()
                unknown.pointer.value
            }
        }
    } catch (failure: Throwable) {
        exported?.let { IUnknownReference(it).close() }
        throw failure
    }
    // Both wrappers have closed. Only the exported interface is owned. The canonical
    // address above is an identity witness and must never be used to call Release.
    val owned = checkNotNull(exported)
    if (takeOwnership != null) return takeOwnership(owned, identity)
    IUnknownReference(owned).use { external ->
        external.queryInterface(IID.IUnknown).getOrThrow().use { check(it.pointer.value == identity) }
        external.queryInterface(IID.IInspectable).getOrThrow().use { alias ->
            check(external.sameIdentity(alias))
        }
    }
}
