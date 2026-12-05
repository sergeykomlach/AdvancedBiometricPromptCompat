package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.contextprovider.AndroidContext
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
