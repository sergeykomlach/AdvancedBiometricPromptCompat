package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.common.misc.HexUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Evaluates the original LiteRT 1.4.2 device rules for the FaceTF performance profile. */
internal object LegacyFaceTfGpuCompatibility {
    const val ASSET_PATH = "tf_bio/legacy_gpu_compatibility.bin"
    const val SNAPSHOT_SIZE = 132_604
    private const val SNAPSHOT_SHA256 = "30d5f4a5a98e82c2f2a9d67ab8b5a0459a64464d022e27af484a09e05c321d20"
    private const val GPU_MODEL = "tflite.gpu_model"
    private const val GPU_STATUS = "tflite.gpu.status"
    private val angleXclipse = Regex("""^angle_\(samsung_xclipse_[0-9]*\)_on_vulkan""")

    fun isSupported(snapshot: ByteArray, info: Map<String, String>): Boolean {
        if (snapshot.size != SNAPSHOT_SIZE) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(snapshot)
        if (!HexUtils.bytesToHex(digest).equals(SNAPSHOT_SHA256, ignoreCase = true)) return false

        val values = info.mapValuesTo(mutableMapOf()) { (key, value) -> canonicalize(key, value) }
        values.remove(GPU_STATUS)
        Rules(snapshot, values).evaluate()
        return values[GPU_STATUS] == "SUPPORTED"
    }

    private fun canonicalize(key: String, value: String): String {
        val normalized = buildString(value.length) {
            for (character in value) {
                append(when (character) {
                    ' ', '-' -> '_'
                    in 'A'..'Z' -> character.lowercaseChar()
                    else -> character
                })
            }
        }
        return if (key == GPU_MODEL) angleXclipse.find(normalized)?.value ?: normalized else normalized
    }

    private class Rules(
        private val snapshot: ByteArray,
        private val values: MutableMap<String, String>
    ) {
        private val buffer = ByteBuffer.wrap(snapshot).order(ByteOrder.LITTLE_ENDIAN)

        fun evaluate() {
            for (node in tables(buffer.getInt(0), 0)) follow(node)
        }

        private fun follow(node: Int) {
            val variable = string(node, 0) ?: return
            val actual = values[variable] ?: return
            val comparison = field(node, 1)?.let { buffer.get(it).toInt() } ?: 0
            for (edge in tables(node, 2)) {
                val expected = string(edge, 0) ?: continue
                val matches = when (comparison) {
                    0 -> actual == expected
                    1 -> actual >= expected
                    2 -> actual <= expected
                    else -> false
                }
                if (!matches) continue

                for (property in tables(edge, 2)) {
                    val key = string(property, 0) ?: continue
                    val value = string(property, 1) ?: continue
                    values[key] = value
                }
                for (child in tables(edge, 1)) follow(child)
                if (comparison == 0) return
            }
        }

        private fun field(table: Int, index: Int): Int? {
            val vtable = table - buffer.getInt(table)
            val slot = Short.SIZE_BYTES * (2 + index)
            if (slot >= unsignedShort(vtable)) return null
            val offset = unsignedShort(vtable + slot)
            return (table + offset).takeIf { offset != 0 }
        }

        private fun unsignedShort(offset: Int): Int =
            buffer.getShort(offset).toInt() and 0xffff

        private fun tables(table: Int, index: Int): IntArray {
            val field = field(table, index) ?: return IntArray(0)
            val vector = field + buffer.getInt(field)
            return IntArray(buffer.getInt(vector)) { item ->
                val offset = vector + Int.SIZE_BYTES * (1 + item)
                offset + buffer.getInt(offset)
            }
        }

        private fun string(table: Int, index: Int): String? {
            val field = field(table, index) ?: return null
            val string = field + buffer.getInt(field)
            return String(snapshot, string + Int.SIZE_BYTES, buffer.getInt(string), Charsets.UTF_8)
        }
    }
}
