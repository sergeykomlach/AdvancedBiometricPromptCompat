package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import android.graphics.Bitmap
import androidx.core.graphics.scale
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.HexUtils
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** FaceTF liveness inference and the shared image sharpness check. */
class FaceAntiSpoofing private constructor(
    private val assetManager: AssetManager,
    private val selection: TfBackendSelection,
    private val cpuThreads: Int?,
    private val model: Model,
    private val spoofThreshold: Float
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
        private const val MINI_FAS_NET_SHA256 =
            "4ff758f470b757d9005b418c9978693f09b8f2a5e7b7ee848c160db21208e1b2"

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
        ): FaceAntiSpoofing = FaceAntiSpoofing(assetManager, selection, null, Model.LEGACY, THRESHOLD)

        internal fun createManaged(
            assetManager: AssetManager,
            selection: TfBackendSelection,
            cpuThreads: Int?,
            spoofThreshold: Float
        ): FaceAntiSpoofing =
            FaceAntiSpoofing(assetManager, selection, cpuThreads, Model.MINI_FAS_NET_V2, spoofThreshold)
    }

    private enum class Model(val assetPath: String, val inputSize: Int) {
        LEGACY(MODEL_FILE, INPUT_IMAGE_SIZE),
        MINI_FAS_NET_V2("tf_bio/minifasnet_v2.tflite", MINI_FAS_NET_INPUT_SIZE)
    }

    @Volatile private var runtime: FaceTfRuntime<Inference>? = null
    private val interpreterLock = Any()
    private var closed = false
    private val imgData: ByteBuffer = ByteBuffer.allocateDirect(
        model.inputSize * model.inputSize * 3 * Float.SIZE_BYTES
    ).apply {
        order(ByteOrder.nativeOrder())
    }
    private val intValues = IntArray(model.inputSize * model.inputSize)
    private val legacyOutputs = if (model == Model.LEGACY) LegacyOutputs() else null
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
                val modelFile = loadModelFile(assetManager, model.assetPath)
                if (model == Model.MINI_FAS_NET_V2) {
                    val digest = MessageDigest.getInstance("SHA-256").apply { update(modelFile.asReadOnlyBuffer()) }
                    check(HexUtils.bytesToHex(digest.digest()).equals(MINI_FAS_NET_SHA256, ignoreCase = true)) {
                        "Unexpected MiniFASNetV2 model"
                    }
                }
                val created = FaceTfRuntime(
                    gpuWorker = FaceTfLivenessGpu,
                    openGpu = if (model == Model.MINI_FAS_NET_V2 && selection.backend == TfBackend.GPU) {
                        { openVerifiedGpu(modelFile) }
                    } else null,
                    openCpu = { openCpu(modelFile) },
                    onGpuFailure = { LogCat.logException(it) }
                )
                synchronized(interpreterLock) {
                    if (closed) created.close() else runtime = created
                }
            } catch (t: Throwable) {
                initializationError = t
                LogCat.logException(t)
            } finally {
                initLatch.countDown()
            }
        }
    }

    private interface Inference : AutoCloseable {
        fun score(input: ByteBuffer): Float
    }

    private fun openCpu(modelFile: ByteBuffer): Inference {
        val threads = TfLiteBackendHelper.cpuThreadCount(selection, cpuThreads)
        val buffer = modelFile.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
        val interpreter = Interpreter(buffer, Interpreter.Options().setNumThreads(threads))
        try {
            if (model == Model.MINI_FAS_NET_V2) {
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
        } catch (failure: Throwable) {
            runCatching { interpreter.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        return object : Inference {
            private val probabilities = Array(1) { FloatArray(3) }

            override fun score(input: ByteBuffer): Float {
                input.rewind()
                return when (model) {
                    Model.LEGACY -> checkNotNull(legacyOutputs).run(interpreter, input)
                    Model.MINI_FAS_NET_V2 -> {
                        probabilities[0].fill(Float.NaN)
                        interpreter.run(input, probabilities)
                        miniFasNetSpoofScore(probabilities[0])
                    }
                }
            }

            override fun close() = interpreter.close()
        }
    }

    private fun openVerifiedGpu(modelFile: ByteBuffer): Inference {
        val compiled = FaceTfCompiledModel.open(assetManager, model.assetPath)
        val gpu = object : Inference {
            private val values = FloatArray(model.inputSize * model.inputSize * 3)

            override fun score(input: ByteBuffer): Float {
                input.rewind()
                input.asFloatBuffer().get(values)
                return miniFasNetSpoofScore(compiled.infer(values)).also {
                    check(it != Float.MAX_VALUE) { "Invalid MiniFASNetV2 GPU output" }
                }
            }

            override fun close() = compiled.close()
        }
        try {
            val probeInput = ByteBuffer.allocateDirect(imgData.capacity()).order(ByteOrder.nativeOrder())
            openCpu(modelFile).use { cpu ->
                for (seed in 0..1) {
                    // Vary both columns and channels to exercise GPU broadcast on startup.
                    probeInput.clear()
                    repeat(probeInput.capacity() / Float.SIZE_BYTES) { index ->
                        val value = (index * (37 + seed * 10) + index / 79 + 53 * seed) and 255
                        probeInput.putFloat(value.toFloat())
                    }
                    val reference = cpu.score(probeInput)
                    check(reference != Float.MAX_VALUE &&
                        abs(gpu.score(probeInput) - reference) <= MINI_FAS_NET_GPU_SCORE_TOLERANCE) {
                        "MiniFASNetV2 GPU score differs from CPU"
                    }
                }
            }
            return gpu
        } catch (failure: Throwable) {
            runCatching { gpu.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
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

    internal fun activeBackend(): TfBackend? = runtime?.backend

    internal fun useCpu() = FaceTfInference.call { runtime?.disableGpu() }

    /**
     * Liveness Detection
     * @param bitmap Input face image
     * @return Score (Low score = Real face, High score = Spoof)
     */
    fun antiSpoofing(bitmap: Bitmap): Float = evaluate(bitmap)?.value ?: Float.MAX_VALUE

    @Synchronized internal fun evaluate(bitmap: Bitmap): FaceTfResult<Float>? {
        if (!waitUntilReady()) {
            LogCat.logError(javaClass.simpleName, "Interpreter is not ready")
            return null
        }
        val current = runtime ?: return null
        val bitmapScale = bitmap.scale(model.inputSize, model.inputSize)
        try {
            bitmapScale.getPixels(intValues, 0, bitmapScale.width, 0, 0, bitmapScale.width, bitmapScale.height)
            when (model) {
                Model.LEGACY -> writeLegacyInput()
                Model.MINI_FAS_NET_V2 -> writeMiniFasNetInput(intValues, imgData)
            }
            return FaceTfInference.call {
                val result = current.evaluate { it.score(imgData) }
                if (result.backend == TfBackend.GPU &&
                    abs(result.value - spoofThreshold) <= MINI_FAS_NET_GPU_SCORE_TOLERANCE) {
                    current.disableGpu()
                    FaceTfResult(current.runCpu { it.score(imgData) }, TfBackend.CPU)
                } else result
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
