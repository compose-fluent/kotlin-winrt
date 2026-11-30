package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManagedComCounterAdoptionTest {
    @Test
    fun adoption_attaches_to_live_storage_without_reinitializing_native_owners() {
        // C++/WinRT's native owner count continues to exist before a Kotlin host.
        // Both platform storage views must attach without writing the initial value.
        PlatformAbi.allocateBytesOwned(16, 8).use { storage ->
            storage.writeInt64(8, 19L)
            val counter = createManagedComReferenceCounterStorage(
                2, RawAddress(storage.pointer.value + 8), storage, 8, initializeStorage = false,
            )
            assertEquals(19L, counter.load())
            assertTrue(counter.compareAndSet(19, 20))
            assertEquals(20L, PlatformAbi.readInt64(RawAddress(storage.pointer.value + 8)))
            counter.store(23)
            assertEquals(23L, PlatformAbi.readInt64(RawAddress(storage.pointer.value + 8)))
        }
    }
}
