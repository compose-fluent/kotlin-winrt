package io.github.composefluent.winrt.samples.toolchain

import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.await
import kotlinx.coroutines.runBlocking
import windows.`data`.json.JsonObject
import windows.foundation.Uri
import windows.foundation.numerics.Vector2
import windows.storage.streams.IBuffer
import windows.storage.streams.InMemoryRandomAccessStream
import windows.storage.streams.readAllBytes
import windows.storage.streams.toByteArray
import windows.storage.streams.toRandomAccessStream
import windows.storage.streams.toWinRTBuffer
import windows.ui.Color

fun windowsSmoke(): String = RuntimeScope.initializeMultithreaded().use {
    val uri = Uri("https://example.org/winrt")
    val host = uri.nativeObject.use { uri.host }
    val json = checkNotNull(JsonObject.parse("""{"name":"WinRT","active":true}"""))
    val name = json.nativeObject.use {
        check(json.getNamedBoolean("active"))
        json.getNamedString("name")
    }
    val color = Color.fromArgb(0xff336699u)
    val vector = Vector2.UnitX + Vector2(2f, 4f)
    val bytes = byteArrayOf(0, 127, -128, -1)
    val buffer = bytes.toWinRTBuffer()
    buffer.nativeObject.use {
        val view: IBuffer = buffer
        check(view.toByteArray().contentEquals(bytes))
    }
    runBlocking {
        val stream: InMemoryRandomAccessStream = bytes.toRandomAccessStream()
        stream.nativeObject.use {
            stream.use {
                check(checkNotNull(stream.flushAsync()).use { it.await() })
                check(stream.readAllBytes(chunkSize = 2).contentEquals(bytes))
            }
        }
    }
    "$host $name $color length=${vector.length()} bytes=${bytes.size}"
}
