package io.github.composefluent.winrt.runtime

internal expect fun platformManagedComBaseTrustEntry(): RawAddress
internal expect fun platformManagedComPointerMethodEntry(index: Int, signature: ComMethodSignature): RawAddress
