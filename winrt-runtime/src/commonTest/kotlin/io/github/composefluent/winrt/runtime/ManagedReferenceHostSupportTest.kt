package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

class ManagedReferenceHostSupportTest {
    @Test
    fun detachReferenceReleasesManagedReferenceImmediately() {
        val events = mutableListOf<String>()

        ManagedReferenceHostSupport.detachReference(
            createReference = {
                events += "create"
                PlatformAbi.nullPointer
            },
            releaseManagedReference = { events += "cleanup" },
        )

        assertEquals(listOf("create", "cleanup"), events)
    }
}
