package io.github.composefluent.winrt.runtime

import kotlin.test.assertTrue

internal fun ComObjectReference.assertReferenceCcwInterfaces() {
    fun assertIdentity(iid: Guid) {
        queryInterface(iid).getOrThrow().use { queried ->
            assertTrue(queried.sameIdentity(this), "QueryInterface($iid) returned a different COM identity")
        }
    }

    assertIdentity(IID.IStringable)
    assertIdentity(IID.IWeakReferenceSource)
    assertIdentity(IID.IMarshal)
    assertIdentity(IID.IAgileObject)
    assertIdentity(IID.IInspectable)
    assertIdentity(IID.IReferenceTrackerTarget)
}
