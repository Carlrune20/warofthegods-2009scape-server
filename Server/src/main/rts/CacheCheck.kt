package rts

import java.io.File

/**
 * Fails fast with a clear message when the cache is missing or only Git LFS pointer files.
 * A clone without git-lfs gets ~130-byte text placeholders instead of the real cache.
 */
object CacheCheck {
    private const val MIN_DATA_SIZE = 10L * 1024 * 1024

    @JvmStatic
    fun verify(path: String) {
        val data = File(path, "main_file_cache.dat2")
        val problem = when {
            !data.exists() -> "is missing"
            data.length() < MIN_DATA_SIZE && data.readText(Charsets.ISO_8859_1).startsWith("version https://git-lfs") ->
                "is a Git LFS pointer, not the real cache"
            data.length() < MIN_DATA_SIZE -> "is only ${data.length()} bytes"
            else -> return
        }
        throw IllegalStateException(
            "Cache file ${data.absolutePath} $problem. Install git-lfs and run " +
                "'git lfs install && git lfs pull' in the repository (see RTS.md), then restart the server."
        )
    }
}
