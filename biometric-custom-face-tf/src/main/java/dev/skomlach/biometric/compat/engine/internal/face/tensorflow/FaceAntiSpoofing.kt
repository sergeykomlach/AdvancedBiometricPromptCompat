package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import android.graphics.Bitmap
import androidx.core.graphics.scale
import dev.skomlach.common.logging.LogCat
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** FaceTF liveness inference and the shared image sharpness check. */
class FaceAntiSpoofing private constructor(
    private val assetManager: AssetManager,
    private val selection: TfBackendSelection,
    private val cpuThreads: Int?,
    private val model: Model
) {

    companion object {
        // Public create() retains the legacy model and its score scale for direct callers.
        const val MODEL_FILE = "tf_bio/FaceAntiSpoofing.tflite"
        const val INPUT_IMAGE_SIZE: Int = 256
        const val THRESHOLD: Float = 0.2f
        const val ROUTE_INDEX: Int = 6
        const val LAPLACE_THRESHOLD: Int = 50
        const val LAPLACIAN_THRESHOLD: Int = 1000
        private const val MODEL_INIT_TIMEOUT_MS = 3_000L

        @Throws(IOException::class)
        private fun loadModelFile(assets: AssetManager, modelFilename: String): MappedByteBuffer {
            assets.openFd(modelFilename).use { fileDescriptor ->
                FileInputStream(fileDescriptor.fileDescriptor).use { inputStream ->
                    val fileChannel = inputStream.channel
                    val startOffset = fileDescriptor.startOffset
                    val declaredLength = fileDescriptor.declaredLength
                    return fileChannel.map(
                        FileChannel.MapMode.READ_ONLY,
                        startOffset,
                        declaredLength
                    )
                }
            }
        }

        fun create(
            assetManager: AssetManager,
            selection: TfBackendSelection
        ): FaceAntiSpoofing = FaceAntiSpoofing(assetManager, selection, null, Model.LEGACY)

        internal fun createManaged(
            assetManager: AssetManager,
            selection: TfBackendSelection,
            cpuThreads: Int?
        ): FaceAntiSpoofing = FaceAntiSpoofing(assetManager, selection, cpuThreads, Model.MINI_FAS_NET_V2)
    }

    private enum class Model(val assetPath: String, val inputSize: Int) {
        LEGACY(MODEL_FILE, INPUT_IMAGE_SIZE),
        MINI_FAS_NET_V2("tf_bio/minifasnet_v2.tflite", MINI_FAS_NET_INPUT_SIZE)
    }

    @Volatile private var runtime: FaceTfRuntime<Interpreter>? = null
    private val interpreterLock = Any()
    private var closed = false
    private val imgData: ByteBuffer = ByteBuffer.allocateDirect(
        model.inputSize * model.inputSize * 3 * Float.SIZE_BYTES
    ).apply {
        order(ByteOrder.nativeOrder())
    }
    private val intValues = IntArray(model.inputSize * model.inputSize)
    private val legacyOutputs = if (model == Model.LEGACY) LegacyOutputs() else null
    private val probabilities = if (model == Model.MINI_FAS_NET_V2) Array(1) { FloatArray(3) } else null
    private val initLatch = CountDownLatch(1)

    @Volatile
    private var initializationError: Throwable? = null

    init {
        startModelInitialization()
    }

    private fun startModelInitialization() {
        FaceTfInference.execute {
            try {
                synchronized(interpreterLock) { if (closed) return@execute }
                val created = TfLiteBackendHelper.openInterpreter(
                    loadModelFile(assetManager, model.assetPath),
                    selection,
                    cpuThreads
                )
                try {
                    if (model == Model.MINI_FAS_NET_V2) {
                        created.run { interpreter ->
                            check(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 1) {
                                "Unexpected MiniFASNetV2 tensor count"
                            }
                            val input = interpreter.getInputTensor(0)
                            val output = interpreter.getOutputTensor(0)
                            check(
                                input.dataType() == DataType.FLOAT32 &&
                                    input.shape().contentEquals(intArrayOf(1, 3, model.inputSize, model.inputSize)) &&
                                    output.dataType() == DataType.FLOAT32 &&
                                    output.shape().contentEquals(intArrayOf(1, 3))
                            ) { "Unexpected MiniFASNetV2 tensor format" }
                        }
                    }
                    synchronized(interpreterLock) {
                        if (closed) created.close() else runtime = created
                    }
                } catch (error: Throwable) {
                    runCatching { created.close() }.exceptionOrNull()?.let(error::addSuppressed)
                    throw error
                }
            } catch (t: Throwable) {
                initializationError = t
                LogCat.logException(t)
            } finally {
                initLatch.countDown()
            }
        }
    }

    fun waitUntilReady(timeoutMs: Long = MODEL_INIT_TIMEOUT_MS): Boolean {
        return try {
            initLatch.await(timeoutMs, TimeUnit.MILLISECONDS) &&
                    runtime != null &&
                    initializationError == null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /**
     * Liveness Detection
     * @param bitmap Input face image
     * @return Score (Low score = Real face, High score = Spoof)
     */
    @Synchronized fun antiSpoofing(bitmap: Bitmap): Float {
        if (!waitUntilReady()) {
            LogCat.logError(javaClass.simpleName, "Interpreter is not ready")
            return Float.MAX_VALUE
        }
        val current = runtime ?: return Float.MAX_VALUE
        val bitmapScale = bitmap.scale(model.inputSize, model.inputSize)
        try {
            bitmapScale.getPixels(intValues, 0, bitmapScale.width, 0, 0, bitmapScale.width, bitmapScale.height)
            when (model) {
                Model.LEGACY -> writeLegacyInput()
                Model.MINI_FAS_NET_V2 -> writeMiniFasNetInput(intValues, imgData)
            }
            return FaceTfInference.call {
                current.run { interpreter ->
                    imgData.rewind()
                    when (model) {
                        Model.LEGACY -> checkNotNull(legacyOutputs).run(interpreter, imgData)
                        Model.MINI_FAS_NET_V2 -> {
                            val output = checkNotNull(probabilities)
                            output[0].fill(Float.NaN)
                            interpreter.run(imgData, output)
                            miniFasNetSpoofScore(output[0])
                        }
                    }
                }
            }
        } finally {
            if (bitmapScale !== bitmap && !bitmapScale.isRecycled) {
                bitmapScale.recycle()
            }
        }
    }

    private fun writeLegacyInput() {
        imgData.rewind()
        val imageStd = 255.0f
        for (pixelValue in intValues) {
            val r = ((pixelValue shr 16) and 0xFF) / imageStd
            val g = ((pixelValue shr 8) and 0xFF) / imageStd
            val b = (pixelValue and 0xFF) / imageStd
            imgData.putFloat(r)
            imgData.putFloat(g)
            imgData.putFloat(b)
        }
    }

    private class LegacyOutputs {
        private val classPredictions = Array(1) { FloatArray(8) }
        private val leafMask = Array(1) { FloatArray(8) }
        private val outputs = HashMap<Int, Any>(2)

        fun run(interpreter: Interpreter, input: ByteBuffer): Float {
            classPredictions[0].fill(0f)
            leafMask[0].fill(0f)
            outputs.clear()
            outputs[runCatching { interpreter.getOutputIndex("Identity") }.getOrDefault(0)] = classPredictions
            outputs[runCatching { interpreter.getOutputIndex("Identity_1") }.getOrDefault(1)] = leafMask
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), outputs)
            var score = 0f
            for (i in classPredictions[0].indices) {
                score += abs(classPredictions[0][i]) * leafMask[0][i]
            }
            return score
        }
    }

    /**
     * Laplacian algorithm to calculate image clarity (blur detection)
     * @param bitmap Input bitmap
     * @return Score (Higher means clearer/more edges)
     */
    fun laplacian(bitmap: Bitmap): Int {
        val bitmapScale = bitmap.scale(INPUT_IMAGE_SIZE, INPUT_IMAGE_SIZE)
        try {
            val width = bitmapScale.width
            val height = bitmapScale.height
            val pixels = IntArray(width * height)
            bitmapScale.getPixels(pixels, 0, width, 0, 0, width, height)

            var score = 0
            for (y in 1 until height - 1) {
                for (x in 1 until width - 1) {
                    val center = getGreyValue(pixels[y * width + x])
                    val up = getGreyValue(pixels[(y - 1) * width + x])
                    val down = getGreyValue(pixels[(y + 1) * width + x])
                    val left = getGreyValue(pixels[y * width + (x - 1)])
                    val right = getGreyValue(pixels[y * width + (x + 1)])
                    val laplaceValue = up + down + left + right - (4 * center)
                    if (abs(laplaceValue) > LAPLACE_THRESHOLD) {
                        score++
                    }
                }
            }
            return score
        } finally {
            if (bitmapScale !== bitmap && !bitmapScale.isRecycled) {
                bitmapScale.recycle()
            }
        }
    }

    private fun getGreyValue(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b).toInt()
    }

    @Synchronized fun close() {
        val current = synchronized(interpreterLock) {
            closed = true
            runtime.also { runtime = null }
        }
        try {
            if (current != null) FaceTfInference.call { current.close() }
        } catch (t: Throwable) {
            LogCat.logException(t)
        }
    }
}
