package dev.skomlach.common.device

import android.content.res.AssetManager
import dev.skomlach.common.translate.BoundedWebResponse
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest

/** Selects whole records from a bundled catalogue. Downloaded catalogues have independent revisions. */
internal object DeviceCatalogueIndex {
    private const val BUCKETS = 4096
    private const val HEADER_BYTES = 4 + 32 // Source length, SHA-256 of the table and source.
    private const val MIN_INDEX_BYTES = HEADER_BYTES + (BUCKETS + 1) * 4
    private const val MAX_INDEX_BYTES = 2 * 1024 * 1024

    // Must match GenerateDeviceCatalogueIndex. The parser still checks the original, unmodified keys.
    private fun bucket(key: String): Int {
        var hash = 0
        for (c in key) if (!c.isWhitespace()) hash = 31 * hash + c.uppercaseChar().lowercaseChar().code
        return hash and (BUCKETS - 1)
    }

    fun candidates(assets: AssetManager, name: String, keys: List<String>): String? {
        // An app can replace a library asset. Only use byte ranges from the matching revision.
        val bytes = assets.open("biometric-catalogues/$name.idx").use { input ->
            val length = input.available()
            if (length !in MIN_INDEX_BYTES..MAX_INDEX_BYTES) return null
            ByteArray(length).also { DataInputStream(input).readFully(it) }
        }
        return assets.open("devices/$name").use { select(bytes, it, name == "by_model.json", keys) }
    }

    internal fun select(bytes: ByteArray, input: InputStream, byModel: Boolean, keys: List<String>): String? {
        if (bytes.size !in MIN_INDEX_BYTES..MAX_INDEX_BYTES || bytes.size % 4 != 0) return null
        val index = ByteBuffer.wrap(bytes)
        val size = index.int
        if (size !in 1..BoundedWebResponse.MAX_BYTES || input.available() != size) return null
        val expected = ByteArray(32).also { index.get(it) }
        val table = index.asIntBuffer()
        val first = BUCKETS + 1
        val count = table[BUCKETS]
        if (count < 0 || table[0] != 0 || first + 2L * count != table.limit().toLong()) return null
        val records = sortedMapOf<Int, Int>()
        for (slot in keys.map(::bucket).distinct()) {
            val from = table[slot]
            val to = table[slot + 1]
            if (from !in 0..count || to !in from..count) return null
            for (i in from until to) {
                val start = table[first + i * 2]
                val end = table[first + i * 2 + 1]
                if (start !in 1 until end || end >= size) return null
                records[start] = end
            }
        }

        // Check the entire asset but keep only matching records in memory, in source order.
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
        val source = DataInputStream(DigestInputStream(input, digest))
        val buffer = ByteArray(32 * 1024)
        var position = 0
        fun consumeUntil(end: Int) {
            while (position < end) {
                val n = minOf(buffer.size, end - position)
                source.readFully(buffer, 0, n)
                position += n
            }
        }
        val result = StringBuilder(if (byModel) "{" else "[")
        for ((start, end) in records) {
            if (start < position) return null
            consumeUntil(start)
            val record = ByteArray(end - start)
            source.readFully(record)
            position = end
            if (result.length > 1) result.append(',')
            result.append(String(record, Charsets.UTF_8))
        }
        consumeUntil(size)
        if (!MessageDigest.isEqual(expected, digest.digest())) return null
        return result.append(if (byModel) '}' else ']').toString()
    }
}
