package io.github.composefluent.windows.toolkit.gradle

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Build-cache restores can preserve size and timestamps. Read bytes for each validation
 * and only reuse verified digests while holding the source store lock. */
internal object PreparedProjectionFileFingerprints {
    fun content(path: Path): ByteArray = Reader().content(path)
    fun content(input: InputStream): ByteArray = Reader().content(input)
    fun hash(path: Path): String = Reader().hash(path)

    /** One reader per sequential scan. Each file starts a fresh digest, even after a failed read. */
    class Reader {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val buffer = ByteArray(16 * 1024)

        fun hash(file: File): String = hash(file.toPath())
        fun hash(path: Path): String = HexFormat.of().formatHex(content(path))
        fun content(path: Path): ByteArray = Files.newInputStream(path).use(::content)

        fun content(input: InputStream): ByteArray {
            digest.reset()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return digest.digest()
                digest.update(buffer, 0, count)
            }
        }
    }
}
