package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer

/** GPU session for the single-input, single-output float FaceTF models. */
internal class FaceTfCompiledModel private constructor(
    private val worker: FaceTfInferenceThread,
    private val environment: Environment,
    private val model: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>
) : AutoCloseable {
    private var closed = false

    fun infer(values: FloatArray): FloatArray = runOnInferenceThread(worker) {
        check(!closed) { "FaceTF compiled model is closed" }
        inputs.single().writeFloat(values)
        model.run(inputs, outputs)
        outputs.single().readFloat()
    }

    override fun close() = runOnInferenceThread<Unit>(worker) {
        if (!closed) {
            closed = true
            closeAll(outputs + inputs + model + environment)?.let { throw it }
        }
    }

    companion object {
        fun open(
            assets: AssetManager,
            path: String,
            backend: CompiledModel.GpuOptions.Backend? = null,
            worker: FaceTfInferenceThread = FaceTfLivenessGpu
        ): FaceTfCompiledModel = open(backend, worker) { options, environment ->
            CompiledModel.create(assets, path, options, environment)
        }

        fun open(
            path: String,
            backend: CompiledModel.GpuOptions.Backend? = null,
            worker: FaceTfInferenceThread = FaceTfLivenessGpu
        ): FaceTfCompiledModel = open(backend, worker) { options, environment ->
            CompiledModel.create(path, options, environment)
        }

        private fun open(
            backend: CompiledModel.GpuOptions.Backend?,
            worker: FaceTfInferenceThread,
            create: (CompiledModel.Options, Environment) -> CompiledModel
        ): FaceTfCompiledModel = runOnInferenceThread(worker) {
            val options = CompiledModel.Options(Accelerator.GPU).apply {
                gpuOptions = CompiledModel.GpuOptions(
                    precision = CompiledModel.GpuOptions.Precision.FP32,
                    backend = backend
                )
            }
            val resources = mutableListOf<AutoCloseable>()
            try {
                val environment = Environment.create().also(resources::add)
                check(Accelerator.GPU in environment.getAvailableAccelerators()) {
                    "LiteRT GPU accelerator is unavailable"
                }
                val model = create(options, environment).also(resources::add)
                val inputs = model.createInputBuffers().also(resources::addAll)
                val outputs = model.createOutputBuffers().also(resources::addAll)
                check(inputs.size == 1 && outputs.size == 1) {
                    "FaceTF compiled model must have one input and one output"
                }
                FaceTfCompiledModel(worker, environment, model, inputs, outputs)
            } catch (failure: Throwable) {
                closeAll(resources.asReversed(), failure)
                throw failure
            }
        }

        private fun <T> runOnInferenceThread(worker: FaceTfInferenceThread, action: () -> T): T = worker.call {
            try {
                action()
            } catch (failure: LiteRtException) {
                // FaceTfRuntime retries runtime GPU failures with the CPU model.
                throw IllegalStateException("LiteRT GPU operation failed", failure)
            }
        }

        private fun closeAll(
            resources: List<AutoCloseable>,
            cause: Throwable? = null
        ): Throwable? {
            var failure = cause
            for (resource in resources) {
                try {
                    resource.close()
                } catch (closeFailure: Throwable) {
                    val firstFailure = failure
                    if (firstFailure == null) {
                        failure = closeFailure
                    } else if (firstFailure !== closeFailure) {
                        firstFailure.addSuppressed(closeFailure)
                    }
                }
            }
            return failure
        }
    }
}
