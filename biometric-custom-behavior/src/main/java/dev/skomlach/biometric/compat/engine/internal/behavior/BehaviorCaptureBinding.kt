package dev.skomlach.biometric.compat.engine.internal.behavior

import android.os.Bundle
import android.view.ViewGroup
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.acquirePassiveBehaviorCapture

/**
 * Capture in caller-owned views with caller-owned submit/restart actions and no library window.
 * Keep this binding open until authentication finishes, then close to restore input settings.
 */
class BehaviorCaptureBinding(
    private val builder: BiometricPromptCompat.Builder,
    private val mode: BehaviorMode,
    private val enroll: Boolean = false,
    private val onReady: (Bundle) -> Unit,
    private val onError: (CharSequence) -> Unit = {}
) : AutoCloseable {
    private var passiveCapture: AutoCloseable? = null
    private var controller: BehaviorCaptureController? = null
    private var closed = false
    private var enrollmentPolicy = EnrollmentPolicy.STANDARD

    /**
     * Call before start for typing enrollment. An unstable ten-key hardware rhythm may
     * request one additional valid capture. The stored profile still contains three samples.
     */
    fun enableAdaptiveEnrollment(): BehaviorCaptureBinding = selectEnrollment(EnrollmentPolicy.ADAPTIVE)

    /**
     * Opt in before start. A slow, unsettled physical keyboard profile may need six
     * valid attempts in total. With a hardware model the four-attempt policy applies.
     * Only the three selected references are saved.
     */
    fun enableExtendedAdaptiveEnrollment(): BehaviorCaptureBinding = selectEnrollment(EnrollmentPolicy.EXTENDED)

    private fun selectEnrollment(policy: EnrollmentPolicy): BehaviorCaptureBinding = apply {
        check(!closed && controller == null && enroll && mode == BehaviorMode.TYPING)
        enrollmentPolicy = policy
    }

    /** Read from onInputReady to announce remaining practice attempts separately from errors. */
    val additionalSamplesRequired: Int get() = controller?.additionalSamplesRequired ?: 0

    val needsAdditionalSample: Boolean get() = additionalSamplesRequired > 0

    /** Without a key surface, typing requires a physical keyboard. */
    fun start() = start(null)

    /** Synchronous compatibility path. Prefer startAsync to keep service queries off the UI thread. */
    fun start(keyboardContainer: ViewGroup?) = install(keyboardContainer, null)

    /** Wait for onInputReady before collecting each sample. Submit results arrive via callbacks. */
    fun startAsync(keyboardContainer: ViewGroup? = null, onInputReady: () -> Unit) =
        install(keyboardContainer, onInputReady)

    private fun install(keyboardContainer: ViewGroup?, onInputReady: (() -> Unit)?) {
        check(!closed) { "Capture binding is closed" }
        if (controller != null) return
        val root = builder.getBehaviorTypingView() ?: builder.getBehaviorSignatureContainer()
            ?: throw IllegalArgumentException("Consumer input views are required")
        val capture = BehaviorCaptureController(root, builder, enroll,
            onReady = { builder.getExtras()?.let(onReady) }, onInputError = onError)
        controller = capture
        try {
            passiveCapture = builder.acquirePassiveBehaviorCapture()
            capture.installConsumer(mode, keyboardContainer, enrollmentPolicy, onInputReady)
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    /** Current number of retained captures. Clear the host field between accepted steps. */
    val collectedSamples: Int get() = controller?.collectedSamples ?: 0

    /** True if already complete on return. With startAsync, use onReady for the final result. */
    fun submit(): Boolean = controller?.submitConsumer() == true
    fun restart() { controller?.restartConsumer() }

    override fun close() {
        if (closed) return
        closed = true
        try {
            controller?.dispose()
        } finally {
            controller = null
            passiveCapture?.close()
            passiveCapture = null
        }
    }
}
