package dev.skomlach.biometric.behavior.litert

import android.content.Context
import android.content.res.AssetManager
import android.os.Looper
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorChannel
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorModels
import dev.skomlach.biometric.compat.engine.internal.behavior.WriterEmbedding
import java.security.MessageDigest

/** CPU inference on immutable packaged assets. No downloaded code or model lookup by account. */
object BehaviorLiteRt {
    /** Call on a background thread before enrollment. Returns the zero-input sanity check score. */
    @JvmStatic
    fun install(context: Context, channel: BehaviorChannel, asset: String, sha256: String, threshold: Float): Float {
        val assets = verifiedAssets(context, asset, sha256)
        val zeroScore = classify(assets, asset, FloatArray(channel.inputSize))
        BehaviorModels.install(channel, sha256, threshold) { classify(assets, asset, it) }
        return zeroScore
    }

    /**
     * Run one local study on the caller's background thread. Neither the encoder nor a profile
     * using it may escape this block. No BehaviorChannel is installed or replaced.
     */
    @JvmStatic
    fun <T> withWriterEmbedding(
        context: Context, asset: String, sha256: String, block: (WriterEmbedding) -> T
    ): T = withWriter(context, asset, sha256, WriterEmbedding.INPUT_SIZE, ::WriterEmbedding, block)

    /** Same lifetime and trust requirements as [withWriterEmbedding], for the temporal schema only. */
    @JvmStatic
    fun <T> withTemporalWriterEmbedding(
        context: Context, asset: String, sha256: String, block: (WriterEmbedding) -> T
    ): T = withWriter(context, asset, sha256, WriterEmbedding.TEMPORAL_INPUT_SIZE, WriterEmbedding.Companion::temporal, block)

    private fun <T> withWriter(
        context: Context, asset: String, sha256: String, size: Int,
        factory: ((FloatArray) -> FloatArray) -> WriterEmbedding, block: (WriterEmbedding) -> T
    ): T {
        val assets = verifiedAssets(context, asset, sha256)
        return withInference(assets, asset, verifyInput = true) { run ->
            val warmup = run(FloatArray(size))
            check(warmup.size == WriterEmbedding.OUTPUT_SIZE && warmup.all { it.isFinite() })
            block(factory(run))
        }
    }

    private fun verifiedAssets(context: Context, asset: String, sha256: String): AssetManager {
        check(Looper.myLooper() != Looper.getMainLooper())
        require(asset.matches(Regex("[a-zA-Z0-9_-]+[.]tflite")))
        val assets = context.applicationContext.assets
        val digest = MessageDigest.getInstance("SHA-256")
        assets.open(asset).use { stream ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 8 * 1024 * 1024)
                digest.update(buffer, 0, count)
            }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == sha256) { "Unexpected model digest" }
        return assets
    }

    // A Behavior worker can retire when idle. Keep the native handles scoped to its current call.
    private fun classify(assets: AssetManager, asset: String, vector: FloatArray): Float =
        withInference(assets, asset) { run -> run(vector).single().also { check(it in 0f..1f) } }

    private fun <T> withInference(
        assets: AssetManager, asset: String, verifyInput: Boolean = false,
        block: ((FloatArray) -> FloatArray) -> T
    ): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        Environment.create().use { environment ->
            val options = CompiledModel.Options(Accelerator.CPU)
            CompiledModel.create(assets, asset, options, environment).use { model ->
                val inputs = model.createInputBuffers()
                try {
                    val outputs = model.createOutputBuffers()
                    try {
                        val input = inputs.single()
                        val output = outputs.single()
                        val owner = Thread.currentThread()
                        var active = true
                        var warmingUp = verifyInput
                        try {
                            return block { vector ->
                                check(Thread.currentThread() === owner && active)
                                input.writeFloat(vector)
                                if (warmingUp) {
                                    // A short write can leave part of a larger input unspecified.
                                    check(input.readFloat().size == vector.size)
                                    warmingUp = false
                                }
                                model.run(inputs, outputs)
                                output.readFloat()
                            }
                        } finally {
                            active = false
                        }
                    } finally {
                        outputs.forEach { it.close() }
                    }
                } finally {
                    inputs.forEach { it.close() }
                }
            }
        }
    }
}
