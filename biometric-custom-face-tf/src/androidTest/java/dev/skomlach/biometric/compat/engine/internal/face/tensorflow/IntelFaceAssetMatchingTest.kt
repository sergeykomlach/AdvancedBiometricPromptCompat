package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.CompiledModel.GpuOptions.Backend
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Exercises detector, alignment, native model inference and the match decision in the test APK.
 * Frames stay in memory. Synthetic reference vectors are registered and removed in the test package.
 */
class IntelFaceAssetMatchingTest {
    @Before
    fun usesIsolatedTestPackage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals("dev.skomlach.biometric.custom.face.tf.test", instrumentation.targetContext.packageName)
        assertEquals(instrumentation.targetContext.packageName, AndroidContext.appContext.packageName)
    }

    @Test
    fun defaultRecognitionGpuMatchesCpuAndPreservesExistingEmbeddings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val config = TfLiteBackendHelper.resolveEffectiveConfig(TensorFlowFaceConfig())
        InstrumentationRegistry.getArguments().getString("faceTfExpectedDeviceClass")?.let { expected ->
            assertEquals("FaceTF policy disagrees with the legacy runtime", expected, config.deviceClass.name)
        }
        Log.i(TAG, "Legacy device policy: sdk=${android.os.Build.VERSION.SDK_INT}, " +
            "cores=${Runtime.getRuntime().availableProcessors()}, class=${config.deviceClass}, " +
            "threshold=${config.maxDistanceThreshold}, matches=${config.requiredConsecutiveMatches}")
        val cpuConfig = TfLiteBackendHelper.resolveEffectiveConfig(
            config.base.copy(backendPreference = TensorFlowBackendPreference.CPU_ONLY)
        )
        val cpuSelection = TfLiteBackendHelper.chooseRecognitionBackend(cpuConfig)
        val autoSelection = TfLiteBackendHelper.chooseRecognitionBackend(config)
        assertEquals(config.deviceClass, cpuConfig.deviceClass)
        assertEquals(cpuConfig.maxDistanceThreshold, config.maxDistanceThreshold, 0f)
        assertEquals(cpuConfig.requiredConsecutiveMatches, config.requiredConsecutiveMatches)
        val detector = newDetector()
        val aligned = mutableListOf<Bitmap>()
        try {
            TestPortraitFrames(instrumentation.context.assets).use { frames ->
                for (row in 0..1) {
                    for (identity in TestPortrait.entries) {
                        frames.withPortrait(identity, row) { bitmap ->
                            aligned += alignPortrait(detector, bitmap, "$identity/$row")
                        }
                    }
                }
            }
            val count = TestPortrait.entries.size
            withIntelModel(context.assets, context.cacheDir, cpuSelection, cpuConfig) { cpu ->
                withIntelModel(context.assets, context.cacheDir, autoSelection, config) { gpu ->
                    awaitGpu(FaceTfRecognitionGpu, gpu::activeBackend)
                    var largestDelta = 0f
                    for ((enrolledIndex, enrolled) in TestPortrait.entries.withIndex()) {
                        val template = "synthetic-${UUID.randomUUID()}"
                        val bitmap = aligned[enrolledIndex]
                        val canonical = cpu.recognizeImage(bitmap, storeExtra = true).single()
                        val automatic = gpu.recognizeImage(bitmap, storeExtra = true).single()
                        assertArrayEquals(embedding(canonical), embedding(automatic), 0f)
                        assertTrue("Could not create isolated synthetic template", cpu.registerNew(template, canonical))
                        try {
                            for ((probeIndex, probe) in TestPortrait.entries.withIndex()) {
                                val candidate = aligned[count + probeIndex]
                                val cpuDistance = recognizeAgainst(cpu, candidate, template)
                                val gpuDistance = recognizeAgainst(gpu, candidate, template)
                                largestDelta = maxOf(largestDelta, abs(gpuDistance - cpuDistance))
                                assertEquals("$enrolled/$probe distance", cpuDistance, gpuDistance, 0.0001f)
                                val expected = if (enrolled == probe) FaceAuthenticationAttemptOutcome.SUCCESS
                                else FaceAuthenticationAttemptOutcome.RETRY
                                assertEquals("CPU $enrolled/$probe outcome", expected, evaluate(cpuDistance, config))
                                assertEquals("GPU $enrolled/$probe outcome", expected, evaluate(gpuDistance, config))
                            }
                        } finally {
                            cpu.delete(template)
                        }
                    }
                    assertEquals(TfBackend.CPU, cpu.activeBackend())
                    assertEquals(TfBackend.GPU, gpu.activeBackend())
                    Log.i(TAG, "Intel AUTO ran on GPU against the CPU templates, maxDelta=$largestDelta")
                }
            }
        } finally {
            aligned.forEach(Bitmap::recycle)
            detector.close()
        }
    }

    @Test
    fun defaultPadGpuMatchesCpuAndRechecksTheBoundaryOnCpu() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val config = TfLiteBackendHelper.resolveEffectiveConfig(TensorFlowFaceConfig())
        val cpuConfig = TfLiteBackendHelper.resolveEffectiveConfig(
            config.base.copy(backendPreference = TensorFlowBackendPreference.CPU_ONLY)
        )
        assertEquals(cpuConfig.antiSpoofingScoreThreshold, config.antiSpoofingScoreThreshold, 0f)
        assertEquals(cpuConfig.antiSpoofingWindowSize, config.antiSpoofingWindowSize)
        assertEquals(cpuConfig.antiSpoofingMinFramesToDecide, config.antiSpoofingMinFramesToDecide)
        assertTrue(TfLiteBackendHelper.hasBundledCpuRuntime())
        val cpuSelection = TfLiteBackendHelper.chooseAntiSpoofingBackend(cpuConfig)
        val autoSelection = TfLiteBackendHelper.chooseAntiSpoofingBackend(config)
        val assets = instrumentation.targetContext.assets
        val detector = newDetector()
        val crops = mutableListOf<Bitmap>()
        try {
            TestPortraitFrames(instrumentation.context.assets).use { frames ->
                for (identity in TestPortrait.entries) {
                    for (row in 0..1) frames.withPortrait(identity, row) { bitmap ->
                        val face = detect(detector, bitmap).single()
                        crops += checkNotNull(createMiniFasNetCrop(bitmap, face.boundingBox))
                    }
                }
            }

            // Exercise the production threshold on the same verified GPU, without compiling
            // a second model or changing its guard. Then replay every portrait on sticky CPU.
            val boundary = crops.size
            crops += boundaryProbe()
            val sequence = crops + crops.take(boundary)
            val cpu = measurePad(assets, cpuSelection, sequence, cpuConfig)
            val margin = cpu.scores[boundary] - config.antiSpoofingScoreThreshold
            assertTrue("Probe no longer covers the PAD guard: $margin",
                margin in 0f..(MINI_FAS_NET_GPU_SCORE_TOLERANCE / 2))
            val gpu = measurePad(assets, autoSelection, sequence, config)
            val maxDelta = cpu.scores.zip(gpu.scores).maxOf { (first, second) -> abs(first - second) }
            Log.i(TAG, "PAD GPU portraits=$boundary, CPU recheck margin=$margin, maxScoreDelta=$maxDelta")
            // The synthetic images exercise runtime parity without an assertion about physical liveness.
            assertEquals(TfBackend.CPU, cpu.backend)
            assertEquals(TfBackend.GPU, gpu.initialBackend)
            assertTrue(cpu.backends.all { it == TfBackend.CPU })
            assertTrue(gpu.backends.take(boundary).all { it == TfBackend.GPU })
            assertTrue("Managed GPU score delta $maxDelta", maxDelta < 1e-4f)
            assertEquals(cpu.decisions, gpu.decisions)
            assertEquals(TfBackend.CPU, gpu.backend)
            assertTrue("The threshold frame and the following frames must run on CPU",
                gpu.backends.drop(boundary).all { it == TfBackend.CPU })
            assertEquals(cpu.scores.drop(boundary), gpu.scores.drop(boundary))
            assertEquals(FaceAntiSpoofingDecision.SPOOF, gpu.decisions[boundary])
        } finally {
            crops.forEach(Bitmap::recycle)
            detector.close()
        }
    }

    @Test
    fun comparesMiniFasFullPrecisionGpuBackendsUsingIdenticalTensors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val config = TfLiteBackendHelper.resolveEffectiveConfig(TensorFlowFaceConfig())
        val context = instrumentation.targetContext
        val assets = context.assets
        val detector = newDetector()
        val inputs = try {
            TestPortraitFrames(instrumentation.context.assets).use { frames ->
                TestPortrait.entries.flatMap { identity ->
                    (0..1).map { row -> frames.withPortrait(identity, row) { bitmap ->
                        val face = detect(detector, bitmap).single()
                        val crop = checkNotNull(createMiniFasNetCrop(bitmap, face.boundingBox))
                        try {
                            val size = MINI_FAS_NET_INPUT_SIZE
                            val pixels = IntArray(size * size)
                            crop.getPixels(pixels, 0, size, 0, 0, size, size)
                            ByteBuffer.allocateDirect(pixels.size * 3 * Float.SIZE_BYTES)
                                .order(ByteOrder.nativeOrder()).also { writeMiniFasNetInput(pixels, it) }
                        } finally {
                            crop.recycle()
                        }
                    } }
                }
            }
        } finally {
            detector.close()
        }
        val model = assets.openFd(MINI_FAS_ASSET).use { file ->
            FileInputStream(file.fileDescriptor).use {
                it.channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)
            }
        }
        val cpu = Interpreter(model, Interpreter.Options().setNumThreads(2)).use { readPadVectors(it, inputs) }
        Log.i(TAG, "GPU matrix CPU outputs=$cpu")
        val threshold = config.antiSpoofingScoreThreshold
        for (backend in listOf(Backend.AUTOMATIC, Backend.OPENCL, Backend.OPENGL)) {
            probePadGpu("original-$backend", inputs, cpu, threshold, required = backend == Backend.AUTOMATIC) {
                FaceTfCompiledModel.open(assets, MINI_FAS_ASSET, backend)
            }
        }

        val nhwcInputs = inputs.map(::toInterleavedInput)
        for (fusePrelu in listOf(false, true)) {
            val label = if (fusePrelu) "nhwc-prelu" else "nhwc"
            val nhwcModel = rewriteMiniFasGpuGraph(model, fusePrelu)
            val nhwcCpu = Interpreter(nhwcModel, Interpreter.Options().setNumThreads(2)).use {
                readPadVectors(it, nhwcInputs)
            }
            val cpuDelta = maxProbabilityDelta(cpu, nhwcCpu)
            Log.i(TAG, "GPU matrix $label CPU maxDelta=$cpuDelta")
            assertTrue("$label changed CPU scores: $cpuDelta", cpuDelta <= 0.0001f)
            val candidate = File.createTempFile("minifas-$label-", ".tflite", context.cacheDir)
            try {
                val graph = nhwcModel.asReadOnlyBuffer().apply { rewind() }
                candidate.writeBytes(ByteArray(graph.remaining()).also { graph.get(it) })
                for (backend in listOf(Backend.OPENCL, Backend.OPENGL)) {
                    probePadGpu("$label-$backend", nhwcInputs, cpu, threshold,
                        required = fusePrelu && backend == Backend.OPENCL) {
                        FaceTfCompiledModel.open(candidate.absolutePath, backend)
                    }
                }
            } finally {
                candidate.delete()
            }
        }
    }

    private fun probePadGpu(
        label: String,
        inputs: List<ByteBuffer>,
        cpu: List<List<Float>>,
        threshold: Float,
        required: Boolean,
        open: () -> FaceTfCompiledModel
    ) {
        val runtime = runCatching(open).getOrElse { failure ->
            if (required) throw AssertionError("$label GPU FP32 is required", failure)
            Log.i(TAG, "GPU matrix $label unavailable: ${failure.cause?.message ?: failure.message}")
            return
        }
        val gpu = runtime.use { compiled ->
            inputs.map { input ->
                val view = input.duplicate().order(ByteOrder.nativeOrder()).apply { rewind() }.asFloatBuffer()
                compiled.infer(FloatArray(view.remaining()).also { view.get(it) }).toList()
            }
        }
        val maxDelta = maxProbabilityDelta(cpu, gpu)
        val mismatches = gpu.zip(cpu).count { (first, second) ->
            classifyFaceAntiSpoofingScore(miniFasNetSpoofScore(first.toFloatArray()), threshold) !=
                classifyFaceAntiSpoofingScore(miniFasNetSpoofScore(second.toFloatArray()), threshold)
        }
        Log.i(TAG, "GPU matrix $label FP32 maxDelta=$maxDelta mismatches=$mismatches outputs=$gpu")
        assertTrue("$label GPU probabilities differ from CPU: $maxDelta", maxDelta <= 0.0001f)
        assertEquals("$label GPU decisions differ from CPU", 0, mismatches)
    }

    private fun maxProbabilityDelta(first: List<List<Float>>, second: List<List<Float>>): Float =
        first.zip(second).maxOf { (reference, actual) ->
            assertEquals("Unexpected MiniFASNetV2 output size", reference.size, actual.size)
            reference.zip(actual).maxOf { (expected, result) -> abs(result - expected) }
        }

    private fun toInterleavedInput(input: ByteBuffer): ByteBuffer {
        val planar = input.duplicate().order(ByteOrder.nativeOrder()).apply { rewind() }.asFloatBuffer()
        val planeSize = MINI_FAS_NET_INPUT_SIZE * MINI_FAS_NET_INPUT_SIZE
        val output = ByteBuffer.allocateDirect(input.capacity()).order(ByteOrder.nativeOrder())
        for (pixel in 0 until planeSize) {
            for (channel in 0..2) output.putFloat(planar.get(channel * planeSize + pixel))
        }
        return output.apply { rewind() }
    }

    /** Test-only rewrite of the pinned model. The original asset and tensor data are untouched. */
    private fun rewriteMiniFasGpuGraph(model: ByteBuffer, fusePrelu: Boolean): ByteBuffer {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(model.asReadOnlyBuffer().apply { rewind() })
        val checksum = digest.digest().joinToString("") { "%02x".format(it) }
        check(checksum == "4ff758f470b757d9005b418c9978693f09b8f2a5e7b7ee848c160db21208e1b2")
        val graph = ByteBuffer.allocateDirect(model.capacity()).order(ByteOrder.LITTLE_ENDIAN)
        graph.put(model.duplicate().apply { clear() }).rewind()
        fun optionalField(table: Int, slot: Int): Int? {
            val vtable = table - graph.getInt(table)
            if (4 + slot * 2 >= graph.getShort(vtable).toInt()) return null
            val offset = graph.getShort(vtable + 4 + slot * 2).toInt()
            return if (offset == 0) null else table + offset
        }
        fun field(table: Int, slot: Int): Int = checkNotNull(optionalField(table, slot))
        fun target(offset: Int): Int = offset + graph.getInt(offset)
        fun vector(table: Int, slot: Int): Int = target(field(table, slot))
        fun intAt(vector: Int, index: Int): Int {
            check(index in 0 until graph.getInt(vector))
            return graph.getInt(vector + 4 + index * 4)
        }
        fun tableAt(vector: Int, index: Int): Int = target(vector + 4 + index * 4)

        val root = graph.getInt(0)
        val opcodes = vector(root, 1)
        fun builtinCode(operator: Int): Int {
            val index = optionalField(operator, 0)?.let(graph::getInt) ?: 0
            val opcode = tableAt(opcodes, index)
            return optionalField(opcode, 0)?.let(graph::get)?.toInt() ?: 0
        }
        val subgraph = tableAt(vector(root, 2), 0)
        val subgraphInputs = vector(subgraph, 1)
        val operatorsField = field(subgraph, 3)
        val operators = target(operatorsField)
        val transpose = tableAt(operators, 0)
        check(builtinCode(transpose) == 39) { "The first node must be TRANSPOSE" }
        val inputs = vector(transpose, 1)
        val outputs = vector(transpose, 2)
        check(graph.getInt(inputs) == 2 && graph.getInt(outputs) == 1 && graph.getInt(subgraphInputs) == 1)
        val input = intAt(subgraphInputs, 0)
        check(intAt(inputs, 0) == input)
        val tensors = vector(subgraph, 0)
        val permutation = tableAt(tensors, intAt(inputs, 1))
        val permutationBuffer = tableAt(vector(root, 4), graph.getInt(field(permutation, 2)))
        val order = vector(permutationBuffer, 0)
        check(graph.getInt(order) == 16 && (0..3).map { graph.getInt(order + 4 + 4 * it) } == listOf(0, 2, 3, 1))
        val transposeOutput = intAt(outputs, 0)
        val shape = vector(tableAt(tensors, transposeOutput), 0)
        val nhwc = (0..3).map { intAt(shape, it) }
        check(nhwc == listOf(1, 80, 80, 3))
        val originalInput = tableAt(tensors, input)
        val originalShape = vector(originalInput, 0)
        check((0..3).map { intAt(originalShape, it) } == listOf(1, 3, 80, 80))
        check(optionalField(originalInput, 7) == null) { "Unexpected input shape signature" }
        val padInputs = vector(tableAt(operators, 1), 1)
        check(intAt(padInputs, 0) == transposeOutput)
        nhwc.forEachIndexed { index, value -> graph.putInt(originalShape + 4 + index * 4, value) }
        graph.putInt(padInputs + 4, input)
        val operatorCount = graph.getInt(operators)
        check(operatorCount == 168)
        val retained = (1 until operatorCount).map { tableAt(operators, it) }.toMutableList()
        if (fusePrelu) {
            val actualConsumers = retained.flatMap { operator ->
                val incoming = vector(operator, 1)
                (0 until graph.getInt(incoming)).map { intAt(incoming, it) }
            }.groupingBy { it }.eachCount()
            val earlier = mutableListOf<Int>()
            val removed = mutableSetOf<Int>()
            val greaterOpcodes = mutableSetOf<Int>()
            var fused = 0
            for (operator in retained) {
                if (builtinCode(operator) == 64) { // SELECT
                    val greater = earlier[earlier.lastIndex - 1]
                    val multiply = earlier.last()
                    check(builtinCode(greater) == 61 && builtinCode(multiply) == 18)
                    val greaterInputs = vector(greater, 1)
                    val multiplyInputs = vector(multiply, 1)
                    val selectInputs = vector(operator, 1)
                    check(graph.getInt(greaterInputs) == 2 && graph.getInt(multiplyInputs) == 2 &&
                        graph.getInt(selectInputs) == 3)
                    val x = intAt(greaterInputs, 0)
                    val alpha = intAt(multiplyInputs, 1)
                    check(x == intAt(multiplyInputs, 0) && x == intAt(selectInputs, 1))
                    val greaterOutput = vector(greater, 2)
                    check(intAt(greaterOutput, 0) == intAt(selectInputs, 0) &&
                        intAt(vector(multiply, 2), 0) == intAt(selectInputs, 2))
                    check(actualConsumers[intAt(selectInputs, 0)] == 1 && actualConsumers[intAt(selectInputs, 2)] == 1)
                    val zero = tableAt(tensors, intAt(greaterInputs, 1))
                    val zeroBuffer = tableAt(vector(root, 4), graph.getInt(field(zero, 2)))
                    val zeroData = vector(zeroBuffer, 0)
                    check(graph.getInt(zeroData) == 4 && graph.getFloat(zeroData + 4) == 0f)
                    val alphaShape = vector(tableAt(tensors, alpha), 0)
                    val channels = intAt(vector(tableAt(tensors, x), 0), 3)
                    check((0..3).map { intAt(alphaShape, it) } == listOf(1, 1, 1, channels))
                    // SELECT(x > 0, x, x * alpha) maps directly to PRELU(x, alpha).
                    check(optionalField(greater, 3) == null)
                    graph.putInt(greaterInputs + 8, alpha)
                    graph.putInt(greaterOutput + 4, intAt(vector(operator, 2), 0))
                    greaterOpcodes += graph.getInt(field(greater, 0))
                    removed += multiply
                    removed += operator
                    fused++
                }
                earlier += operator
            }
            check(fused == 33 && greaterOpcodes.size == 1 && removed.size == 66)
            val greaterOpcode = tableAt(opcodes, greaterOpcodes.single())
            graph.put(field(greaterOpcode, 0), 54) // PRELU
            graph.putInt(field(greaterOpcode, 3), 54)
            retained.removeAll(removed)
        }
        graph.putInt(operators, retained.size)
        retained.forEachIndexed { index, entry ->
            val offset = operators + 4 + index * 4
            graph.putInt(offset, entry - offset)
        }
        return graph
    }

    private fun readPadVectors(model: Interpreter, inputs: List<ByteBuffer>): List<List<Float>> = inputs.map { input ->
        val output = arrayOf(FloatArray(3))
        model.run(input.duplicate().order(ByteOrder.nativeOrder()).apply { rewind() }, output)
        assertTrue("Model returned a non-finite score", output[0].all(Float::isFinite))
        output[0].toList()
    }

    @Test
    fun enrollmentSkipsTwoDetectedFacesAndResumesOnOneFace() {
        val detector = newDetector()
        try {
            val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
            TestPortraitFrames(testAssets).use { frames ->
                val capture = FaceCaptureSession(SoftwareBiometricWorkSession())
                frames.withPair(TestPortrait.FIRST_TWIN, TestPortrait.UNRELATED) { bitmap ->
                    val count = detect(detector, bitmap).size
                    assertEquals("ML Kit must see two distinct faces in the same enrollment frame", 2, count)
                    assertFalse(capture.enqueueDetectedFrame(count, true, nowMs = 0L, onDiscontinuity = {}) {
                        error("Ambiguous frame reached enrollment")
                    })
                    assertEquals(FaceCaptureGap.AMBIGUOUS_FACES, capture.consumeDiscontinuity())
                    assertFalse(capture.enqueueDetectedFrame(count, true, nowMs = 300L, onDiscontinuity = {}) {
                        error("A frame with multiple distinct faces reached enrollment")
                    })
                    assertEquals(FaceCaptureGap.MULTIPLE_FACES, capture.consumeDiscontinuity())
                }
                frames.withPortrait(TestPortrait.FIRST_TWIN, row = 0) { bitmap ->
                    val count = detect(detector, bitmap).size
                    assertTrue(capture.enqueueDetectedFrame(count, true, nowMs = 400L, onDiscontinuity = {}) { ticket ->
                        assertTrue(capture.owns(ticket))
                    })
                    capture.releaseFrame()
                }
            }
        } finally {
            detector.close()
        }
    }

    private fun newDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .build()
    )

    private fun detect(detector: FaceDetector, bitmap: Bitmap): List<Face> =
        Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)), 15, TimeUnit.SECONDS)

    private fun withIntelModel(
        assets: AssetManager,
        cacheDir: File,
        selection: TfBackendSelection,
        config: EffectiveTensorFlowFaceConfig,
        block: (TFLiteObjectDetectionAPIModel) -> Unit
    ) {
        val model = TFLiteObjectDetectionAPIModel.createIntelManaged(
            assets, cacheDir, selection, config.recognitionCpuThreads,
            config.maxDistanceThreshold, config.mismatchGraceDistanceDelta
        )
        try {
            assertTrue("Intel 0095 failed to initialize (${selection.backend})", model.waitUntilReady(10_000))
            block(model)
        } finally {
            model.close()
        }
    }

    // Fixed RGB noise/ramp mixture calibrated on the pinned MiniFASNetV2 (CPU score ~0.085020).
    private fun boundaryProbe(): Bitmap {
        val random = java.util.Random(0)
        fun channel(index: Int): Int {
            val ramp = (index * 37 + index / 79 + 5) and 255
            return (random.nextInt(256) * 533846 + ramp * 466154 + 500000) / 1000000
        }
        val size = MINI_FAS_NET_INPUT_SIZE
        val pixels = IntArray(size * size) { i ->
            android.graphics.Color.rgb(channel(i * 3), channel(i * 3 + 1), channel(i * 3 + 2))
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private data class PadMeasurements(
        val scores: List<Float>,
        val decisions: List<FaceAntiSpoofingDecision>,
        val backends: List<TfBackend>,
        val initialBackend: TfBackend?,
        val backend: TfBackend?
    )

    private fun measurePad(
        assets: AssetManager,
        selection: TfBackendSelection,
        crops: List<Bitmap>,
        config: EffectiveTensorFlowFaceConfig
    ): PadMeasurements {
        val model = FaceAntiSpoofing.createManaged(
            assets, selection, config.antiSpoofingCpuThreads, config.antiSpoofingScoreThreshold
        )
        try {
            assertTrue("MiniFASNetV2 failed to initialize (${selection.backend})", model.waitUntilReady(10_000))
            if (selection.backend == TfBackend.GPU) awaitGpu(FaceTfLivenessGpu, model::activeBackend)
            val initialBackend = model.activeBackend()
            val scores = mutableListOf<Float>()
            val decisions = mutableListOf<FaceAntiSpoofingDecision>()
            val backends = mutableListOf<TfBackend>()
            for ((index, crop) in crops.withIndex()) {
                val result = checkNotNull(model.evaluate(crop)) { "PAD produced no result for crop $index" }
                backends += result.backend
                val score = result.value
                assertTrue("Invalid PAD output for crop $index (${selection.backend}): $score", score in 0f..1f)
                scores += score
                val window = FaceAntiSpoofingWindow(
                    config.antiSpoofingWindowSize,
                    config.antiSpoofingMinFramesToDecide,
                    config.antiSpoofingScoreThreshold
                )
                repeat(config.antiSpoofingMinFramesToDecide - 1) {
                    assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(score, result.backend))
                }
                decisions += window.add(score, result.backend)
            }
            return PadMeasurements(scores, decisions, backends, initialBackend, model.activeBackend())
        } finally {
            model.close()
        }
    }

    private fun alignPortrait(detector: FaceDetector, bitmap: Bitmap, label: String): Bitmap {
        val faces = detect(detector, bitmap)
        assertEquals("Expected one ML Kit face for $label", 1, faces.size)
        val face = faces.single()
        return checkNotNull(alignIntelFace(bitmap, face)) {
            val landmarks = mapOf(
                "rightEye" to FaceLandmark.RIGHT_EYE,
                "leftEye" to FaceLandmark.LEFT_EYE,
                "noseBase" to FaceLandmark.NOSE_BASE,
                "rightMouth" to FaceLandmark.MOUTH_RIGHT,
                "leftMouth" to FaceLandmark.MOUTH_LEFT
            ).mapValues { (_, type) -> face.getLandmark(type)?.position }
            "Intel alignment rejected synthetic portrait $label: ${bitmap.width}x${bitmap.height}, " +
                "yaw=${face.headEulerAngleY}, pitch=${face.headEulerAngleX}, roll=${face.headEulerAngleZ}, landmarks=$landmarks"
        }
    }

    private fun embedding(result: SimilarityClassifier.Recognition): FloatArray {
        val vectors = checkNotNull(result.extra as? Array<*>) { "Intel enrollment returned no vector" }
        val vector = checkNotNull(vectors.singleOrNull() as? FloatArray) {
            "Intel enrollment returned an invalid vector"
        }
        assertEquals("Unexpected Intel embedding dimension", FaceEmbeddingSpace.INTEL.dimensions, vector.size)
        return vector
    }

    private fun recognizeAgainst(
        model: TFLiteObjectDetectionAPIModel,
        bitmap: Bitmap,
        template: String
    ): Float {
        val result = model.recognizeImage(bitmap, storeExtra = false).single()
        assertEquals(template, result.id)
        assertNull("Authentication exposes no embedding", result.extra)
        return checkNotNull(result.distance)
    }

    private fun awaitGpu(worker: FaceTfInferenceThread, activeBackend: () -> TfBackend?) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            // The model is published just before its initialization leaves the worker queue.
            if (activeBackend() == TfBackend.GPU && worker.tryCall { true } == true) return
            SystemClock.sleep(25)
        }
        throw AssertionError("GPU not ready for inference after 10 s, backend=${activeBackend()}")
    }

    private fun evaluate(distance: Float, config: EffectiveTensorFlowFaceConfig): FaceAuthenticationAttemptOutcome {
        var attempt = FaceAuthenticationAttempt(FaceAuthenticationAttemptOutcome.RETRY, FaceAuthenticationAttemptState())
        repeat(config.requiredConsecutiveMatches) {
            attempt = evaluateFaceAuthenticationAttempt(
                attempt.state, "synthetic-reference", distance,
                config.maxDistanceThreshold, config.requiredConsecutiveMatches
            )
        }
        return attempt.outcome
    }

    private companion object {
        const val TAG = "FaceTfAssetTest"
        const val MINI_FAS_ASSET = "tf_bio/minifasnet_v2.tflite"
    }
}

private enum class PortraitSheet(val fileName: String, val columns: Int, val rows: Int) {
    ORIGINAL("synthetic-portrait-sheet.png", 3, 2),
    PAIRS("synthetic-portrait-pairs.png", 4, 4)
}

private enum class TestPortrait(val sheet: PortraitSheet, val column: Int, val referenceRow: Int) {
    FIRST_TWIN(PortraitSheet.ORIGINAL, 0, 0),
    SECOND_TWIN(PortraitSheet.ORIGINAL, 1, 0),
    UNRELATED(PortraitSheet.ORIGINAL, 2, 0),
    PAIR_01(PortraitSheet.PAIRS, 0, 0),
    PAIR_02(PortraitSheet.PAIRS, 1, 0),
    PAIR_03(PortraitSheet.PAIRS, 2, 0),
    PAIR_04(PortraitSheet.PAIRS, 3, 0),
    PAIR_05(PortraitSheet.PAIRS, 0, 2),
    PAIR_06(PortraitSheet.PAIRS, 1, 2),
    PAIR_07(PortraitSheet.PAIRS, 2, 2),
    PAIR_08(PortraitSheet.PAIRS, 3, 2)
}

/** Bounded test frame source. Only the instrumentation APK can load these assets. */
private class TestPortraitFrames(private val assets: AssetManager) : AutoCloseable {
    private val sheets = mutableMapOf<PortraitSheet, Bitmap>()

    fun <T> withPortrait(identity: TestPortrait, row: Int, consume: (Bitmap) -> T): T {
        val grid = identity.sheet
        val x = identity.column
        val y = identity.referenceRow + row
        require(row in 0..1 && x in 0 until grid.columns && y in 0 until grid.rows)
        val sheet = sheets.getOrPut(grid) {
            assets.open("facetf-fixtures/${grid.fileName}").use { checkNotNull(BitmapFactory.decodeStream(it)) }
        }
        // The 1254 px sheet has fractional tile widths. Divide the edges independently.
        val left = x * sheet.width / grid.columns
        val top = y * sheet.height / grid.rows
        val right = (x + 1) * sheet.width / grid.columns
        val bottom = (y + 1) * sheet.height / grid.rows
        val frame = Bitmap.createBitmap(sheet, left, top, right - left, bottom - top)
        try {
            return consume(frame)
        } finally {
            frame.recycle()
        }
    }

    fun <T> withPair(first: TestPortrait, second: TestPortrait, consume: (Bitmap) -> T): T =
        withPortrait(first, 0) { left ->
            withPortrait(second, 0) { right ->
                val pair = Bitmap.createBitmap(left.width * 2, left.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(pair)
                    canvas.drawBitmap(left, null, Rect(0, 0, left.width, pair.height), null)
                    canvas.drawBitmap(right, null, Rect(left.width, 0, pair.width, pair.height), null)
                    consume(pair)
                } finally {
                    pair.recycle()
                }
            }
        }

    override fun close() {
        sheets.values.forEach(Bitmap::recycle)
        sheets.clear()
    }
}
