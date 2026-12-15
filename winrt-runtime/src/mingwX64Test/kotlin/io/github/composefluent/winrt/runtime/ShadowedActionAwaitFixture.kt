package io.github.composefluent.winrt.runtime

// This file's private extension has the same fully qualified name and signature as the runtime one.
private suspend fun WinRTAsyncActionReference.await(): Unit = error("fixture produced a non-null action")

internal suspend fun awaitShadowedActionMethod(receiver: ActionMethodFixture) =
    requireNotNull(receiver.start()).await()
