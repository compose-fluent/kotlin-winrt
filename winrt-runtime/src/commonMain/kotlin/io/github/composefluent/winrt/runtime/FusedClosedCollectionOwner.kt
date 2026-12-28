package io.github.composefluent.winrt.runtime

// Keep all lease operations internal. The two public helpers have different
// Kotlin list bases, so neither exposes ownership methods in its public API.
internal sealed interface FusedClosedCollectionOwner : IWinRTObject, AutoCloseable

private inline fun <T> FusedClosedCollectionOwner.access(
    vector: WinRTListProjection.FromAbiHelper<*>.() -> T,
    view: WinRTReadOnlyListProjection.FromAbiHelper<*>.() -> T,
): T = when (this) {
    is WinRTListProjection.FromAbiHelper<*> -> vector()
    is WinRTReadOnlyListProjection.FromAbiHelper<*> -> view()
}

internal val FusedClosedCollectionOwner.pointerBits: Long get() =
    access({ embeddedPointerBits }, { embeddedPointerBits })

internal val FusedClosedCollectionOwner.identityShape: ClosedProjectionShape get() =
    access({ fusedShape }, { fusedShape })

private val FusedClosedCollectionOwner.registration: Any? get() =
    access({ currentRegistration }, { currentRegistration })

private val FusedClosedCollectionOwner.calls: Int get() = access({ leaseCount }, { leaseCount })

private fun FusedClosedCollectionOwner.changeCalls(old: Int, new: Int) =
    access({ changeLeases(old, new) }, { changeLeases(old, new) })

private fun FusedClosedCollectionOwner.changeRegistration(old: Any?, new: Any?) =
    access({ swapRegistration(old, new) }, { swapRegistration(old, new) })

internal val FusedClosedCollectionOwner.isFusedDisposed: Boolean get() {
    val count = calls
    return if (pointerBits == 0L || count == PROMOTED) nativeObject.isDisposed else count < 0
}

internal val FusedClosedCollectionOwner.isFusedUnpublished: Boolean get() =
    pointerBits != 0L && registration == null

internal fun FusedClosedCollectionOwner.matchesUnpublishedFusedKey(key: Long): Boolean =
    access(
        { embeddedPointerBits == key && key != 0L && currentRegistration == null },
        { embeddedPointerBits == key && key != 0L && currentRegistration == null },
    )

internal fun FusedClosedCollectionOwner.transferFusedToIdentity() =
    changeRegistration(null, this)

private fun FusedClosedCollectionOwner.persist(old: Any?): Boolean {
    val cleaner = registerEmbeddedPointer(this, RawAddress(pointerBits))
    if (changeRegistration(old, cleaner)) return true
    disarmEmbeddedPointer(cleaner)
    return false
}

internal fun FusedClosedCollectionOwner.persistFusedIfUnpublished() {
    if (isFusedUnpublished) persist(null)
}

// Called under the identity shard lock. Never take the promotion lock here.
internal fun FusedClosedCollectionOwner.detachFusedFromIdentity(persist: Boolean) {
    while (true) {
        val current = registration
        if (current !== this) {
            (current as ComObjectReference).detachEmbeddedFromIdentity(this, persist)
            return
        }
        if (if (persist) persist(this) else changeRegistration(this, null)) return
    }
}

// Caller holds the promotion lock until it publishes the typed reference.
internal fun FusedClosedCollectionOwner.materializeVector(): WinRTCollectionReferenceBase {
    while (true) {
        val current = registration
        val closed = calls < 0 || current === ReleasedEmbeddedRegistration
        if (!closed && current == null) {
            persistFusedIfUnpublished()
            continue
        }
        val adopted = if (closed) ReleasedEmbeddedRegistration else checkNotNull(current)
        val candidate = when (this) {
            is WinRTListProjection.FromAbiHelper<*> -> WinRTVectorReference(this, identityShape, adopted)
            is WinRTReadOnlyListProjection.FromAbiHelper<*> -> WinRTVectorViewReference(this, identityShape, adopted)
        }
        // A final active call may still need to detach and release the original registration.
        if (closed) return candidate.also { it.seedEmbeddedCalls(Int.MIN_VALUE) }
        if (!changeRegistration(current, candidate)) continue
        while (true) {
            val count = calls
            candidate.seedEmbeddedCalls(count)
            if (changeCalls(count, PROMOTED)) return candidate
        }
    }
}

private fun FusedClosedCollectionOwner.releaseVector() {
    while (true) {
        val current = registration
        if (current === ReleasedEmbeddedRegistration) return
        if (current === this) {
            ComWrappersSupport.detachEmbeddedIdentityOwnership(pointerBits, this, persist = false)
            continue
        }
        if (!changeRegistration(current, ReleasedEmbeddedRegistration)) continue
        if (current != null) disarmEmbeddedPointer(current)
        releaseAfterTracking { disposeComAbi(RawAddress(pointerBits)) }
        return
    }
}

internal fun FusedClosedCollectionOwner.closeVector() {
    if (pointerBits == 0L) return nativeObject.close()
    bumpRcwInvalidationEpoch()
    var immediate = false
    var promoted = false
    withObjectReferenceLock(this) {
        closeAgileLease({ calls }, ::changeCalls, { promoted = true }, { immediate = true })
    }
    if (immediate) releaseVector() else if (promoted) nativeObject.close()
}

@NoNativeInline
internal fun FusedClosedCollectionOwner.beginNestedVectorCall() {
    beginAgileLease({ calls }, ::changeCalls) { nativeObject.beginEmbeddedCall() }
}

@NoNativeInline
internal fun FusedClosedCollectionOwner.endNestedVectorCall() {
    endAgileLease({ calls }, ::changeCalls, { nativeObject.endEmbeddedCall() }, ::releaseVector)
}

@NoNativeInline
internal fun FusedClosedCollectionOwner.beginExternalVectorCall(): RawComObjectReferenceSupport? =
    nativeObject.beginCallWithState()

@NoNativeInline
internal fun FusedClosedCollectionOwner.externalVectorPointer(state: RawComObjectReferenceSupport?): RawComPtr =
    nativeObject.pointerForCallState(state)

@NoNativeInline
internal fun FusedClosedCollectionOwner.endExternalVectorCall(state: RawComObjectReferenceSupport?) =
    nativeObject.endCallWithState(state)

internal inline fun <T> FusedClosedCollectionOwner.withVectorPointer(block: (RawComPtr) -> T): T {
    val bits = pointerBits
    val state = if (bits != 0L) {
        if (!changeCalls(0, 1)) beginNestedVectorCall()
        null
    } else {
        beginExternalVectorCall()
    }
    try {
        return block(if (bits != 0L) RawComPtr(bits) else externalVectorPointer(state))
    } finally {
        if (bits != 0L) {
            if (!changeCalls(1, 0)) endNestedVectorCall()
            winRTKeepAlive(this)
        } else {
            endExternalVectorCall(state)
        }
    }
}
