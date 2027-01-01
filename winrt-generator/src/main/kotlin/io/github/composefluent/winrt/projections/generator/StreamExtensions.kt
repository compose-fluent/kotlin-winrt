package io.github.composefluent.winrt.projections.generator

internal fun streamExtensions(names: Set<String>, demand: NativeInstanceMemberDemand?): KotlinProjectionFile? {
    val ns = "Windows.Storage.Streams"
    fun has(type: String, vararg members: String) = "$ns.$type" in names &&
        members.all { demand?.retain("$ns.$type", it) != false }
    fun used(type: String, name: String) = demand?.usesExtension("$ns.$type", name) != false
    if (!has("IBuffer", "length", "capacity") || !has("Buffer") ||
        demand?.retainsFactories("$ns.Buffer") == false) return null
    val read = used("IInputStream", "readAllBytes") && has("IInputStream", "readAsync") && has("InputStreamOptions")
    val write = used("IOutputStream", "writeBytes") && has("IOutputStream", "writeAsync", "flushAsync")
    if (!read && !write) return null
    val create = write && used("InMemoryRandomAccessStream", "toRandomAccessStream") &&
        has("InMemoryRandomAccessStream") && has("IRandomAccessStream", "seek") &&
        demand?.retainsFactories("$ns.InMemoryRandomAccessStream") != false
    val pkg = projectionClassNameForQualifiedName("$ns.IBuffer").packageName
    val source = buildString {
        appendLine("""
            @file:Suppress("$KOTLIN_WINRT_GENERATED_SUPPRESS_MARKER")
            @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

            package $pkg

            import io.github.composefluent.winrt.runtime.IWinRTObject
            import io.github.composefluent.winrt.runtime.await
            import kotlinx.coroutines.currentCoroutineContext
            import kotlinx.coroutines.ensureActive
        """.trimIndent())
        if (read) appendLine("""

            /** Reads from the current position through EOF. Leaves the stream open. */
            public suspend fun IInputStream.readAllBytes(chunkSize: Int = 65536): ByteArray {
              require(chunkSize > 0) { "chunkSize must be positive." }
              val context = currentCoroutineContext()
              context.ensureActive()
              val buffer = Buffer(chunkSize.toUInt())
              buffer.nativeObject.use { owner ->
                var bytes = ByteArray(0)
                var size = 0
                while (true) {
                  context.ensureActive()
                  buffer.length = 0u
                  val operation = checkNotNull(readAsync(buffer, chunkSize.toUInt(), InputStreamOptions.Partial))
                  operation.use {
                    val result = checkNotNull(it.await())
                    // ReadAsync may return a different buffer or reuse the input's RCW.
                    val reference = (result as? IWinRTObject)?.nativeObject
                    reference.takeUnless { it === owner }.use {
                      val length = result.length
                      if (length == 0u) return if (size == bytes.size) bytes else bytes.copyOf(size)
                      check(length <= (Int.MAX_VALUE - size).toUInt()) { "Stream exceeds ByteArray size limit." }
                      val end = size + length.toInt()
                      if (end > bytes.size) {
                        val capacity = maxOf(end.toLong(), bytes.size * 2L).coerceAtMost(Int.MAX_VALUE.toLong())
                        bytes = bytes.copyOf(capacity.toInt())
                      }
                      result.copyTo(bytes, destinationOffset = size, count = length.toInt())
                      size = end
                    }
                  }
                }
              }
            }
        """.trimIndent())
        if (write) appendLine("""

            /** Writes all bytes at the current position. An empty write still honors [flush]. */
            public suspend fun IOutputStream.writeBytes(bytes: ByteArray, flush: Boolean = true) {
              val context = currentCoroutineContext()
              context.ensureActive()
              var offset = 0
              var count = bytes.size
              while (offset < bytes.size) {
                context.ensureActive()
                val buffer = bytes.toWinRTBuffer(offset, count)
                val written = buffer.nativeObject.use {
                  checkNotNull(writeAsync(buffer)).use { it.await() }
                }
                check(written in 1u..count.toUInt()) { "Invalid WriteAsync byte count." }
                offset += written.toInt()
                // Bound subsequent copies if the stream only accepts short writes.
                count = minOf(written.toInt(), bytes.size - offset)
              }
              if (flush) {
                context.ensureActive()
                check(checkNotNull(flushAsync()).use { it.await() }) { "FlushAsync failed." }
              }
            }
        """.trimIndent())
        if (create) appendLine("""

            /** Returns a new caller-owned memory stream positioned at zero. */
            public suspend fun ByteArray.toRandomAccessStream(): InMemoryRandomAccessStream {
              currentCoroutineContext().ensureActive()
              val stream = InMemoryRandomAccessStream()
              try {
                stream.writeBytes(this)
                stream.seek(0uL)
                return stream
              } catch (failure: Throwable) {
                stream.nativeObject.use { stream.use { throw failure } }
              }
            }
        """.trimIndent())
    }
    return KotlinProjectionFile(
        relativePath = "${pkg.replace('.', '/')}/WinRTStreamExtensions.kt",
        packageName = pkg,
        contents = source,
    )
}
