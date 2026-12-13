package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RealCameraProviderLifecycleTest {
    @Test
    fun stoppingWipesTheLastFrameAndReleasesTheBuffers() {
        val provider = RealCameraProvider(AndroidContext.appContext)
        fun field(name: String) = RealCameraProvider::class.java.getDeclaredField(name).apply { isAccessible = true }
        val planes = listOf("yData", "uData", "vData").associateWith { name ->
            byteArrayOf(12, 34, 56).also { field(name).set(provider, it) }
        }
        val colors = intArrayOf(0xff123456.toInt(), 0xff654321.toInt())
        field("argbPixels").set(provider, colors)

        provider.stop()
        provider.stop()

        for ((name, bytes) in planes) {
            assertTrue(bytes.all { it == 0.toByte() })
            assertEquals(0, (field(name).get(provider) as ByteArray).size)
        }
        assertTrue(colors.all { it == 0 })
        assertEquals(0, (field("argbPixels").get(provider) as IntArray).size)
    }

    @Test
    fun stoppingAnUnopenedProviderPreservesAnotherOwnersCameraUse() {
        val provider = RealCameraProvider(AndroidContext.appContext)
        // The simulated camera service has no usable route unless the library owns a camera.
        assertTrue(SensorPrivacyCheck.isCameraInUse())
        SensorPrivacyCheck.notifySelfCameraOpened()
        try {
            provider.stop()
            provider.stop()
            assertFalse(SensorPrivacyCheck.isCameraInUse())
        } finally {
            SensorPrivacyCheck.notifySelfCameraClosed()
        }
        assertTrue(SensorPrivacyCheck.isCameraInUse())
    }
}
