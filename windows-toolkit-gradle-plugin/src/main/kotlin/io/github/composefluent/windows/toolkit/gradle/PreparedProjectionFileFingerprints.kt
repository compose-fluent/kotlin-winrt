package io.github.composefluent.windows.toolkit.gradle

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Build-cache restores can preserve size and timestamps. Read bytes for each validation
 * and only reuse verified digests while holding the source store lock. */
internal object PreparedProjectionFileFingerprints {
    fun content(path: Path): ByteArray = Files.newInputStream(path).use(::content)

    fun content(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return digest.digest()
            digest.update(buffer, 0, count)
        }
    }

    fun hash(path: Path): String = HexFormat.of().formatHex(content(path))
}
