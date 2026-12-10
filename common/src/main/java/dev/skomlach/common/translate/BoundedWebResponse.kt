package dev.skomlach.common.translate

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Includes the limit itself; an oversized response never becomes a partial success. */
internal object BoundedWebResponse {
    const val MAX_BYTES = 10 * 1024 * 1024

    fun readUtf8(input: InputStream, maxBytes: Int = MAX_BYTES, checkDeadline: () -> Unit = {}): String? {
        require(maxBytes in 1..MAX_BYTES)
        val buffer = ByteArray(minOf(8 * 1024, maxBytes + 1))
        ByteArrayOutputStream().use { result ->
            while (true) {
                checkDeadline()
                // Read at most one byte beyond the limit, including for chunked responses.
                val length = input.read(buffer, 0, minOf(buffer.size, maxBytes - result.size() + 1))
                if (length == -1) {
                    checkDeadline()
                    return result.toString("UTF-8")
                }
                if (result.size() + length > maxBytes) return null
                result.write(buffer, 0, length)
            }
        }
    }
}
