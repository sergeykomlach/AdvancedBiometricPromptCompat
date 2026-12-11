package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.hardware.camera2.CameraCharacteristics

internal data class FaceCameraSource private constructor(
    val cameraId: String,
    private val lensFacing: Int,
    private val hardwareLevel: Int?
) {
    val trusted: Boolean
        get() = lensFacing == CameraCharacteristics.LENS_FACING_FRONT && hardwareLevel != null &&
                hardwareLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL

    fun matches(cameraId: String, lensFacing: Int?, hardwareLevel: Int?): Boolean =
        this == from(cameraId, lensFacing, hardwareLevel)

    companion object {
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
