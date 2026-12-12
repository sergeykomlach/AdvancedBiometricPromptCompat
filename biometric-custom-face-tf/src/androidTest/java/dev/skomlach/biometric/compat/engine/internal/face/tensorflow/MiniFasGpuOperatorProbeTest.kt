package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.CompiledModel.GpuOptions.Backend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/** Runs pieces of the pinned graph with numeric activations in the self-targeting test APK. */
class MiniFasGpuOperatorProbeTest {
    @Test
    fun openClSelectUsesTheConditionAtEachColumn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("dev.skomlach.biometric.custom.face.tf.test", context.packageName)
        val original = context.assets.open("tf_bio/minifasnet_v2.tflite").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        check(digest == "4ff758f470b757d9005b418c9978693f09b8f2a5e7b7ee848c160db21208e1b2")

        val width = 40
        val channels = 32
        val rowSize = width * channels
        val count = 40 * rowSize
        val activation = FloatArray(count) { ((it % 17) - 8) * 0.25f }
        val multiply = cutMiniFasGraph(original, listOf(4), 142)
        val select = cutMiniFasGraph(original, listOf(3, 4, 5), 143)
        val modelFile = File.createTempFile("minifas-select-", ".tflite", context.cacheDir)
        try {
            val multiplied = runCpu(multiply, activation)
            val expected = FloatArray(count) { if (activation[it] > 0f) activation[it] else multiplied[it] }
            val columnZeroMismatches = expected.indices.count { index ->
                val firstColumn = index / rowSize * rowSize + index % channels
                val oldResult = if (activation[firstColumn] > 0f) activation[index] else multiplied[index]
                abs(expected[index] - oldResult) > TOLERANCE
            }
            assertTrue("The input must expose a SELECT that reuses column zero", columnZeroMismatches > 0)
            assertParity("CPU", expected, runCpu(select, activation))

            modelFile.writeBytes(ByteArray(select.remaining()).also { select.duplicate().get(it) })
            val gpu = FaceTfInference.call {
                FaceTfCompiledModel.open(modelFile.absolutePath, Backend.OPENCL).use { it.infer(activation) }
            }
            assertParity("OpenCL FP32", expected, gpu)
            Log.i(TAG, "The previous column-zero condition would fail $columnZeroMismatches/$count values")
        } finally {
            modelFile.delete()
        }
    }

    private fun runCpu(model: ByteBuffer, values: FloatArray): FloatArray =
        Interpreter(model, Interpreter.Options().setUseXNNPACK(false)).use { interpreter ->
            val input = ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
            input.asFloatBuffer().put(values)
            val output = ByteBuffer.allocateDirect(interpreter.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
            interpreter.run(input, output)
            FloatArray(output.capacity() / Float.SIZE_BYTES) { output.getFloat(it * Float.SIZE_BYTES) }
        }

    private fun assertParity(backend: String, expected: FloatArray, actual: FloatArray) {
        assertEquals("Unexpected $backend output size", expected.size, actual.size)
        assertTrue("$backend returned a non-finite activation", actual.all(Float::isFinite))
        val maxDelta = expected.indices.maxOf { abs(expected[it] - actual[it]) }
        Log.i(TAG, "GREATER → MUL → SELECT $backend maxDelta=$maxDelta")
        assertTrue("$backend SELECT changed the expected output: $maxDelta", maxDelta <= TOLERANCE)
    }

    private fun cutMiniFasGraph(bytes: ByteArray, nodes: List<Int>, output: Int): ByteBuffer {
        val model = ByteBuffer.allocateDirect(bytes.size + 32).order(ByteOrder.LITTLE_ENDIAN)
        model.put(bytes)
        model.position((bytes.size + 3) and -4)
        fun field(table: Int, slot: Int): Int {
            val vtable = table - model.getInt(table)
            val relative = model.getShort(vtable + 4 + 2 * slot).toInt()
            check(relative > 0)
            return table + relative
        }
        fun target(field: Int): Int = field + model.getInt(field)
        val root = model.getInt(0)
        val graphVector = target(field(root, 2))
        val subgraph = target(graphVector + 4)
        val operatorVector = target(field(subgraph, 3))
        val operators = nodes.map { target(operatorVector + 4 + 4 * it) }
        model.putInt(operatorVector, operators.size)
        operators.forEachIndexed { index, table ->
            val offset = operatorVector + 4 + 4 * index
            model.putInt(offset, table - offset)
        }
        for ((slot, tensor) in listOf(1 to 140, 2 to output)) {
            val field = field(subgraph, slot)
            model.putInt(field, model.position() - field)
            model.putInt(1)
            model.putInt(tensor)
        }
        // The original signature refers to the full graph's input and output tensors.
        // LiteRT can derive a default signature from the probe's own inputs and outputs.
        val signatures = target(field(root, 7))
        check(model.getInt(signatures) == 1)
        model.putInt(signatures, 0)
        return model.apply { flip() }
    }

    private companion object {
        const val TAG = "FaceTfGpuOperatorProbe"
        const val TOLERANCE = 0.0001f
    }
}
