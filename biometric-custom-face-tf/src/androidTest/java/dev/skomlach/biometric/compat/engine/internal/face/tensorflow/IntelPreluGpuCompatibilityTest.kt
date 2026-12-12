package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.sqrt

class IntelPreluGpuCompatibilityTest {
    @Test
    fun packagedOverlayPreservesCpuEmbeddingsAndRunsOnGpuInFp32() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("dev.skomlach.biometric.custom.face.tf.test", context.packageName)
        val stock = context.assets.open(ASSET).use { it.readBytes() }
        val candidate = IntelFaceGpuModel.build(context.assets, ByteBuffer.wrap(stock))
        assertArrayEquals(expandScalarPreluSlopes(stock), candidate)
        val inputs = List(3, ::numericInput)
        val stockCpu = probeCpu(stock, inputs)
        val candidateCpu = probeCpu(candidate, inputs)
        val cpuDelta = unitEmbeddingDelta(stockCpu, candidateCpu)
        Log.i(TAG, "Intel stock CPU vs expanded CPU maximum normalized L2 difference=$cpuDelta")
        assertTrue("Scalar expansion changed the CPU output: $cpuDelta", cpuDelta <= 0.0001)

        val candidateGpu = IntelFaceGpuModel.open(context.assets, context.cacheDir, ByteBuffer.wrap(stock)).use { runtime ->
            inputs.map(runtime::infer)
        }
        val gpuDelta = unitEmbeddingDelta(stockCpu, candidateGpu)
        Log.i(TAG, "Intel packaged GPU FP32 vs stock CPU maximum normalized L2 difference=$gpuDelta")
        assertTrue("Packaged GPU output diverges from the CPU: $gpuDelta", gpuDelta <= 0.0001)
    }

    private fun probeCpu(model: ByteArray, inputs: List<FloatArray>): List<FloatArray> {
        val modelBuffer = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder())
        modelBuffer.put(model).rewind()
        return Interpreter(modelBuffer, Interpreter.Options().setNumThreads(1)).use { interpreter ->
            assertArrayEquals(intArrayOf(1, 128, 128, 3), interpreter.getInputTensor(0).shape())
            assertArrayEquals(intArrayOf(1, 256), interpreter.getOutputTensor(0).shape())
            val input = ByteBuffer.allocateDirect(128 * 128 * 3 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
            inputs.map { values ->
                input.asFloatBuffer().put(values)
                val output = arrayOf(FloatArray(256) { Float.NaN })
                interpreter.run(input, output)
                output.single()
            }
        }
    }

    // Structured numeric input only. This test never reads a profile, camera, or person.
    private fun numericInput(variant: Int): FloatArray = FloatArray(128 * 128 * 3) { index ->
        val y = index / (128 * 3)
        val x = index / 3 % 128
        val channel = index % 3
        val sample = (x * (3 + variant) + y * (11 + 2 * variant) + channel * 57 +
            ((x xor y) and 7) * 13) and 255
        sample / 127.5f - 1f
    }

    private fun unitEmbeddingDelta(baseline: List<FloatArray>, comparison: List<FloatArray>): Double =
        baseline.indices.maxOf { index ->
            val reference = baseline[index]
            val candidate = comparison[index]
            assertEquals("Unexpected Intel output size", reference.size, candidate.size)
            val firstNorm = sqrt(reference.sumOf { it.toDouble() * it })
            val secondNorm = sqrt(candidate.sumOf { it.toDouble() * it })
            assertTrue("Embedding norm must be finite and nonzero", firstNorm.isFinite() && firstNorm > 0 &&
                secondNorm.isFinite() && secondNorm > 0)
            sqrt(reference.indices.sumOf { element ->
                val difference = reference[element] / firstNorm - candidate[element] / secondNorm
                difference * difference
            })
        }

    private companion object {
        const val TAG = "FaceTfIntelGpuProbe"
        const val ASSET = "tf_bio/intel0095_float32.tflite"
    }
}

/** Candidate rewrite in memory only, specific to the bundled Intel 0095 file. */
private fun expandScalarPreluSlopes(bytes: ByteArray): ByteArray {
    val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    check(sha256 == "0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0")
    val model = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    fun field(table: Int, index: Int): Int {
        val vtable = table - model.getInt(table)
        val offset = 4 + index * 2
        if (offset >= model.getShort(vtable).toInt()) return 0
        val value = model.getShort(vtable + offset).toInt()
        return if (value == 0) 0 else table + value
    }

    fun vectorOffset(table: Int, index: Int): Int = field(table, index).let { field ->
        if (field == 0) 0 else field + model.getInt(field)
    }

    fun vector(table: Int, index: Int, indirect: Boolean = false): List<Int> {
        val start = vectorOffset(table, index)
        if (start == 0) return emptyList()
        return List(model.getInt(start)) { element ->
            val offset = start + 4 + element * 4
            model.getInt(offset) + if (indirect) offset else 0
        }
    }

    fun scalar(table: Int, index: Int): Int = field(table, index).let { if (it == 0) 0 else model.getInt(it) }

    val root = model.getInt(0)
    val operatorCodes = vector(root, 1, indirect = true)
    val subgraph = vector(root, 2, indirect = true).single()
    val buffers = vector(root, 4, indirect = true)
    val tensors = vector(subgraph, 0, indirect = true)
    val operators = vector(subgraph, 3, indirect = true)
    val inputUses = operators.flatMap { vector(it, 1) }.groupingBy { it }.eachCount()
    val bufferUses = tensors.map { scalar(it, 2) }.groupingBy { it }.eachCount()
    val metadataBuffers = vector(root, 5) + vector(root, 6, indirect = true).map { scalar(it, 1) }

    data class Expansion(val shapeChannelOffset: Int, val dataField: Int, val channels: Int, val slopeBits: Int)

    val expansions = operators.mapNotNull { op ->
        // BuiltinOperator.PRELU in the TensorFlow Lite schema.
        if (scalar(operatorCodes[scalar(op, 0)], 3) != 54) return@mapNotNull null
        val inputs = vector(op, 1)
        check(inputs.size == 2 && vector(op, 2).size == 1)
        val (activationIndex, slopeIndex) = inputs
        val activation = vector(tensors[activationIndex], 0)
        val slope = tensors[slopeIndex]
        check(activation.size == 4 && activation.last() > 1)
        check(vector(slope, 0) == listOf(1, 1, 1) && vector(slope, 7).isEmpty())
        check(field(slope, 1).let { it == 0 || model.get(it) == 0.toByte() })
        val bufferIndex = scalar(slope, 2)
        check(inputUses[slopeIndex] == 1 && bufferUses[bufferIndex] == 1 && bufferIndex !in metadataBuffers)
        val slopeData = vectorOffset(buffers[bufferIndex], 0)
        check(model.getInt(slopeData) == Float.SIZE_BYTES)
        Expansion(vectorOffset(slope, 0) + 12, field(buffers[bufferIndex], 0), activation.last(), model.getInt(slopeData + 4))
    }
    check(expansions.size == 48)

    val candidate = ByteBuffer.allocate(bytes.size + expansions.sumOf { 16 + it.channels * 4 })
        .order(ByteOrder.LITTLE_ENDIAN)
    candidate.put(bytes)
    for (expansion in expansions) {
        val (shapeChannelOffset, dataField, channels, slopeBits) = expansion
        // Buffer.data's first byte is 16-byte aligned, matching the TFLite schema.
        val padding = (-(candidate.position() + 4)) and 15
        candidate.position(candidate.position() + padding)
        val vectorStart = candidate.position()
        candidate.putInt(channels * Float.SIZE_BYTES)
        repeat(channels) { candidate.putInt(slopeBits) }
        candidate.putInt(shapeChannelOffset, channels)
        candidate.putInt(dataField, vectorStart - dataField)
    }
    return candidate.array().copyOf(candidate.position())
}
