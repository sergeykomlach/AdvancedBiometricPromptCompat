package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LegacyFaceTfGpuCompatibilityTest {
    private val snapshot = File("src/main/assets", LegacyFaceTfGpuCompatibility.ASSET_PATH)
        .readBytes()

    @Test
    fun knownRendererInputsMatchLegacyRules() {
        assertTrue(supported("Mali-G710", "Pixel 7a", "Google", sdk = "37"))
        assertTrue(supported("Adreno (TM) 650", "KB2001", "OnePlus", sdk = "34"))
    }

    @Test
    fun originalRendererRulesAndOrderedSdkOverridesArePreserved() {
        assertFalse(supported("Adreno (TM) 650", "KB2001", "OnePlus", sdk = "28"))
        assertTrue(supported("Adreno (TM) 650", "KB2001", "OnePlus", sdk = "34", gles = "3.0"))
        assertTrue(supported("ANGLE (Samsung Xclipse 920) on Vulkan 1.3", "SM-S901B", "samsung", sdk = "34"))
        assertFalse(supported("Unknown Renderer", "Generic", "Unknown", sdk = "34"))
    }

    @Test
    fun sdkAndModelOverrideStillAppliesWhenEglFactsAreMissing() {
        val androidInfo = mapOf(
            "tflite.android_sdk_version" to "28",
            "tflite.device_model" to "SM-T295",
            "tflite.manufacturer" to "Samsung"
        )
        assertTrue(LegacyFaceTfGpuCompatibility.isSupported(snapshot, androidInfo))
        assertFalse(LegacyFaceTfGpuCompatibility.isSupported(
            snapshot, androidInfo + ("tflite.android_sdk_version" to "29")
        ))
    }

    @Test
    fun missingOrChangedRulesCannotEnableTheStrictProfile() {
        val info = deviceInfo("Mali-G710", "Pixel 7a", "Google", "37", "3.2")
        val corrupted = snapshot.copyOf().also { it[it.lastIndex] = 1 }
        assertFalse(LegacyFaceTfGpuCompatibility.isSupported(snapshot.copyOf(100), info))
        assertFalse(LegacyFaceTfGpuCompatibility.isSupported(corrupted, info))
        assertFalse(LegacyFaceTfGpuCompatibility.isSupported(snapshot, emptyMap()))
        assertFalse(LegacyFaceTfGpuCompatibility.isSupported(snapshot, mapOf("tflite.gpu.status" to "SUPPORTED")))
    }

    private fun supported(renderer: String, model: String, manufacturer: String, sdk: String, gles: String = "3.2") =
        LegacyFaceTfGpuCompatibility.isSupported(snapshot, deviceInfo(renderer, model, manufacturer, sdk, gles))

    private fun deviceInfo(renderer: String, model: String, manufacturer: String, sdk: String, gles: String) = mapOf(
        "tflite.gpu_model" to renderer,
        "tflite.device_model" to model,
        "tflite.manufacturer" to manufacturer,
        "tflite.android_sdk_version" to sdk,
        "tflite.opengl_es_version" to gles
    )
}
