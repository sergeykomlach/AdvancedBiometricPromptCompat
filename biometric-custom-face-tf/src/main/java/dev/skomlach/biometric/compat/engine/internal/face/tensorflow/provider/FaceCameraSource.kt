package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCharacteristics
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.AuthenticationCallback
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule

internal data class FaceCameraSource private constructor(
    val cameraId: String,
    private val lensFacing: Int,
    private val hardwareLevel: Int?,
    val usb: UvcAttachment? = null
) {
    val trusted: Boolean
        // Reject the external hardware value even on backports. It is an inlined camera metadata value.
        @SuppressLint("InlinedApi")
        get() = usb == null && lensFacing == CameraCharacteristics.LENS_FACING_FRONT && hardwareLevel != null &&
                hardwareLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL

    fun matches(cameraId: String, lensFacing: Int?, hardwareLevel: Int?): Boolean =
        this == from(cameraId, lensFacing, hardwareLevel)

    companion object {
        fun direct(attachment: UvcAttachment) = FaceCameraSource(
            attachment.name, CameraCharacteristics.LENS_FACING_EXTERNAL, null, attachment)

        fun from(cameraId: String, lensFacing: Int?, hardwareLevel: Int?): FaceCameraSource? =
            when (lensFacing) {
                CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.LENS_FACING_EXTERNAL ->
                    FaceCameraSource(cameraId, lensFacing, hardwareLevel)
                else -> null
            }

        fun preferred(sources: List<FaceCameraSource>): FaceCameraSource? =
            sources.firstOrNull { it.trusted } ?: sources.firstOrNull()
    }
}

/** One handoff from preparation to capture. Capability queries never consume or replace it. */
internal class FaceCameraPreparations {
    class Attempt(
        private val provider: IFrameProvider?,
        private val source: FaceCameraSource? = null,
        private val ready: Boolean = false
    ) {
        fun approved(source: FaceCameraSource?) = Attempt(provider, source, true)

        fun permits(candidate: IFrameProvider, selected: FaceCameraSource?): Boolean =
            ready && provider === candidate && source == selected
    }

    private data class CaptureSource(val generation: Any, val camera: FaceCameraSource?)

    private var providerGeneration = Any()
    @Volatile private var current: Attempt? = null

    @Synchronized fun begin(provider: IFrameProvider) = Attempt(provider).also { current = it }

    fun owns(attempt: Attempt): Boolean = current === attempt

    @Synchronized fun confirm(attempt: Attempt, source: FaceCameraSource?): Boolean {
        if (!owns(attempt)) return false
        current = attempt.approved(source)
        return true
    }

    // Replacing the provider invalidates a handoff, even if the original provider is restored.
    @Synchronized fun invalidate() {
        providerGeneration = Any()
        if (current != null) current = Attempt(null)
    }

    @Synchronized fun permitsCapture(
        preparation: Attempt?, provider: IFrameProvider, source: FaceCameraSource?, callback: AuthenticationCallback?
    ): Boolean {
        if (preparation?.permits(provider, source) == false) return false
        // Direct manager calls are independent. Core retries share the session guard.
        val request = callback as? SoftwareBiometricModule.AuthCallback ?: return true
        return request.bindCaptureSource(CaptureSource(providerGeneration, source))
    }

    @Synchronized fun take(): Attempt? = current.also { current = null }
}
