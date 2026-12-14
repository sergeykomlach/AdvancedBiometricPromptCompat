package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import android.util.Size
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RealCameraProviderLifecycleTest {
    @Test
    fun analysisPrefersComparableFourByThreeSizesWithoutDroppingToVgaOrUsingFullSensorFrames() {
        val hd = Size(1280, 720)
        val sensor = Rect(0, 0, 4000, 3000)
        val available = listOf(Size(640, 480), hd, Size(1920, 1080), Size(4000, 3000))
        assertEquals(hd, chooseFacePreviewSize(available, sensor))
        for (size in listOf(Size(960, 720), Size(1024, 768), Size(1280, 960))) {
            assertEquals(size, chooseFacePreviewSize(available + size, sensor))
        }
        assertEquals(Size(1024, 768), chooseFacePreviewSize(
            available + listOf(Size(1280, 960), Size(1024, 768)), sensor
        ))
    }

    @Test
    fun analysisRespectsNativeWideSensorPortraitSizesAndSingleOutput() {
        val portrait = Size(720, 960)
        val hd = Size(720, 1280)
        assertEquals(hd, chooseFacePreviewSize(listOf(portrait, hd), Rect(0, 0, 1080, 1920)))
        assertEquals(portrait, chooseFacePreviewSize(listOf(hd, portrait), null))
        assertEquals(Size(640, 480), chooseFacePreviewSize(listOf(Size(640, 480)), null))
    }

    @Test
    fun startupRequiresBothReportedStatesAndDropsQueuedFramesFromBeforeConvergence() {
        val startup = FaceCameraWarmup()
        startup.update(CaptureResult.CONTROL_AE_STATE_SEARCHING, CaptureResult.CONTROL_AWB_STATE_LOCKED, 10)
        assertFalse(startup.acceptsFrame(10, 1000))
        startup.update(CaptureResult.CONTROL_AE_STATE_LOCKED, CaptureResult.CONTROL_AWB_STATE_SEARCHING, 20)
        assertFalse(startup.acceptsFrame(20, 1033))
        startup.update(CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.CONTROL_AWB_STATE_CONVERGED, 40)
        assertFalse(startup.acceptsFrame(30, 1066))
        assertTrue(startup.acceptsFrame(40, 1100))
        startup.update(CaptureResult.CONTROL_AE_STATE_SEARCHING, null, 50)
        assertTrue(startup.acceptsFrame(50, 1133))
    }

    @Test
    fun startupHandlesOptionalKeysAndCapsTheWaitEvenWithoutCameraCallbacks() {
        val partial = FaceCameraWarmup()
        partial.update(null, CaptureResult.CONTROL_AWB_STATE_SEARCHING, 10)
        assertFalse(partial.acceptsFrame(10, 1000))
        partial.update(null, CaptureResult.CONTROL_AWB_STATE_CONVERGED, 20)
        assertTrue(partial.acceptsFrame(20, 1033))
        val unsupported = FaceCameraWarmup()
        unsupported.update(null, null, null)
        assertTrue(unsupported.acceptsFrame(1, 1000))

        val next = FaceCameraWarmup()
        assertFalse(next.acceptsFrame(1, 9000))
        assertFalse(next.acceptsFrame(2, 9499))
        assertTrue(next.acceptsFrame(3, 9500))
        val stuck = FaceCameraWarmup()
        stuck.update(CaptureResult.CONTROL_AE_STATE_INACTIVE, null, 3)
        assertFalse(stuck.acceptsFrame(3, 9500))
        assertTrue(stuck.acceptsFrame(4, 10000))
    }

    @Test
    fun delayedCancellationCannotStopAReplacementCapture() {
        val provider = RealCameraProvider(AndroidContext.appContext)
        val owner = SoftwareBiometricWorkSession()
        val pixels = byteArrayOf(99)
        fun field(name: String) = RealCameraProvider::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("captureOwner").set(provider, owner)
        field("yData").set(provider, pixels)
        provider.stopIfOwnedBy(SoftwareBiometricWorkSession())
        assertEquals(99, pixels[0].toInt())
        owner.cancel()
        provider.stopIfOwnedBy(owner)
        assertEquals(0, pixels[0].toInt())
    }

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
