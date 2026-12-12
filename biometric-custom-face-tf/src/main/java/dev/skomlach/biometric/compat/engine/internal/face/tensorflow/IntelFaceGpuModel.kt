package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import dev.skomlach.common.misc.HexUtils
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Creates the exact channel-broadcast variant of the stock Intel embedding graph. */
internal object IntelFaceGpuModel {
    private const val PATCH_ASSET = "tf_bio/intel0095_gpu_prelu.patch"
    private const val STOCK_SIZE = 4_500_984
    private const val STOCK_HASH = "0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0"
    private const val PATCH_SIZE = 32_536
    private const val PATCH_HASH = "5531889efa4b5c6c11b3c7d71dcfb000fe866087b53a59d861bfcda5308c2316"
    private const val PATCHED_HASH = "f9eb9d5829943cb6734f9e36193f8b5cb89e556331ba77fa4b1044a734ba43a7"
    private const val REPLACEMENT_COUNT = 48 * 2
    private const val REPLACEMENT_SIZE = Int.SIZE_BYTES * 2

    fun open(assets: AssetManager, cacheDir: File, stock: ByteBuffer): FaceTfCompiledModel {
        try {
            val model = build(assets, stock)
            val file = File.createTempFile("intel0095-gpu-", ".tflite", cacheDir)
            try {
                file.writeBytes(model)
                return FaceTfCompiledModel.open(file.absolutePath, worker = FaceTfRecognitionGpu)
            } finally {
                // LiteRT opens the temporary graph synchronously and owns its mapped bytes.
                file.delete()
            }
        } catch (error: IOException) {
            throw IllegalStateException("Unable to prepare the Intel GPU model", error)
        }
    }

    fun build(assets: AssetManager, stock: ByteBuffer): ByteArray {
        val source = stock.asReadOnlyBuffer()
        check(source.remaining() == STOCK_SIZE && matchesHash(source, STOCK_HASH)) {
            "Unexpected original Intel model"
        }
        val overlay = ByteArray(PATCH_SIZE)
        DataInputStream(assets.open(PATCH_ASSET)).use { input ->
            input.readFully(overlay)
            check(input.read() == -1) { "Unexpected Intel GPU overlay size" }
        }
        val patch = ByteBuffer.wrap(overlay).order(ByteOrder.LITTLE_ENDIAN)
        check(matchesHash(patch, PATCH_HASH)) { "Unexpected Intel GPU overlay" }

        val candidate = ByteBuffer.allocate(STOCK_SIZE + PATCH_SIZE - REPLACEMENT_COUNT * REPLACEMENT_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
        candidate.put(source)
        var nextOffset = 0
        repeat(REPLACEMENT_COUNT) {
            val offset = patch.int
            check(offset % Int.SIZE_BYTES == 0 && offset in nextOffset..STOCK_SIZE - Int.SIZE_BYTES) {
                "Invalid Intel GPU overlay offset"
            }
            candidate.putInt(offset, patch.int)
            nextOffset = offset + Int.SIZE_BYTES
        }
        candidate.put(patch)
        val bytes = candidate.array()
        check(matchesHash(ByteBuffer.wrap(bytes), PATCHED_HASH)) { "Unexpected Intel GPU model" }
        return bytes
    }

    private fun matchesHash(buffer: ByteBuffer, expected: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(buffer.asReadOnlyBuffer())
        return HexUtils.bytesToHex(digest.digest()).equals(expected, ignoreCase = true)
    }
}
