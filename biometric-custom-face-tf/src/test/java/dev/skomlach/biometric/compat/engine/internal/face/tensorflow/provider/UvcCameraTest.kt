package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.Manifest
import android.app.PendingIntent
import android.graphics.Color
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Process
import android.os.Looper
import android.util.Size
import com.mikimn.droiduvc.StreamFormat
import com.mikimn.droiduvc.StreamMode
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.BiometricTrustLevel
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricSensorAccess
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.SensorCheckStage
import dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.BiometricTrustPolicy
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.PreparationCallback
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.TensorFlowFaceUnlockManager
import dev.skomlach.common.contextprovider.AndroidContext
import java.nio.ByteBuffer
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.setField
import org.robolectric.shadows.ShadowUsbManager
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.StreamConfigurationMapBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [UvcCameraTest.Process64::class, UvcCameraTest.Usb::class])
class UvcCameraTest {
    @Implements(UsbManager::class)
    class Usb : ShadowUsbManager() {
        lateinit var reply: PendingIntent
        @Implementation fun requestPermission(device: UsbDevice, intent: PendingIntent) {
            check(device.deviceName == "/dev/bus/usb/001/002")
            reply = intent
        }
    }

    @Implements(Process::class)
    class Process64 {
        companion object {
            @JvmStatic @Implementation fun is64Bit() = true
        }
    }

    private val app = RuntimeEnvironment.getApplication()
    private val usb = app.getSystemService(UsbManager::class.java)!!

    private fun webcam(
        direction: Int = UsbConstants.USB_DIR_IN, product: Int = 2, name: String = "/dev/bus/usb/001/002"
    ): UsbDevice {
        val endpoint = Shadow.newInstanceOf(UsbEndpoint::class.java).apply {
            setField(this, "mAddress", direction or 1)
            setField(this, "mAttributes", UsbConstants.USB_ENDPOINT_XFER_ISOC)
        }
        fun video(subclass: Int) = Shadow.newInstanceOf(UsbInterface::class.java).apply {
            setField(this, "mClass", UsbConstants.USB_CLASS_VIDEO)
            setField(this, "mSubclass", subclass)
            setField(this, "mEndpoints", if (subclass == 2) arrayOf(endpoint) else emptyArray<UsbEndpoint>())
        }
        return Shadow.newInstanceOf(UsbDevice::class.java).apply {
            setField(this, "mName", name)
            setField(this, "mVendorId", 1)
            setField(this, "mProductId", product)
            setField(this, "mInterfaces", arrayOf(video(1), video(2)))
        }
    }

    @Test fun automaticFaceRetriesStayOnThePreparedCameraUntilANewRequest() {
        val first = webcam()
        val second = webcam(name = "/dev/bus/usb/001/003")
        shadowOf(usb).addOrUpdateUsbDevice(first, true)
        shadowOf(usb).addOrUpdateUsbDevice(second, true)
        val provider = RealCameraProvider(app)
        val preparations = FaceCameraPreparations()
        val captures = mutableListOf<String>()
        val failures = mutableListOf<AuthenticationFailureReason?>()
        var successes = 0
        // Drive the real request and retry scheduler without loading a native face model.
        val manager = object : AbstractSoftwareBiometricManager() {
            override val biometricType = BiometricType.BIOMETRIC_FACE
            override fun getTimeoutMessage() = "Timeout"
            override fun resetLockOut() = Unit
            override fun resetPermanentLockOut() = Unit
            override fun getPermissions() = emptyList<String>()
            override fun isHardwareDetected() = provider.isHardwareSupported()
            override fun hasEnrolledBiometric() = true
            override fun getManagers() = emptySet<Any>()
            override fun remove(extra: Bundle?) = Unit
            override fun getEnrollBundle(name: String?) = Bundle()
            override fun getEnrolls() = listOf("profile")
            override fun getEnrollmentSnapshot() = SoftwareBiometricEnrollment.Available(getEnrolls())
            override fun authenticate(crypto: CryptoObject?, flags: Int, cancel: android.os.CancellationSignal?,
                callback: AuthenticationCallback?, handler: android.os.Handler?, extra: Bundle?) {
                val prepared = preparations.take()
                val source = checkNotNull(provider.selectCaptureCamera())
                val result = checkNotNull(callback)
                if (!preparations.permitsCapture(prepared, provider, source, result)) {
                    result.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
                    return
                }
                captures += source.cameraId
                if (source.usb?.name == first.deviceName) {
                    if (captures.size == 2) shadowOf(usb).removeUsbDevice(first)
                    result.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_TIMEOUT, null)
                } else result.onAuthenticationSucceeded(AuthenticationResult(null))
            }
        }
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_FACE,
            SoftwareBiometricRuntime(555, manager, null, 0), null, Runnable::run, Runnable::run)
        val listener = object : AuthenticationListener {
            override fun onHelp(msg: CharSequence?) = Unit
            override fun onSuccess(moduleTag: Int, biometricCryptoObject: BiometricCryptoObject?) { successes++ }
            override fun onFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
                failures += reason
            }
            override fun onCanceled(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) = Unit
        }
        fun start() {
            val attempt = preparations.begin(provider)
            assertTrue(preparations.confirm(attempt, provider.selectCaptureCamera()))
            module.authenticateWithExtras(null, androidx.core.os.CancellationSignal(), listener,
                RestartPredicatesImpl.defaultPredicate(), Bundle())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        }
        start()
        assertEquals(listOf(first.deviceName, first.deviceName), captures)
        assertEquals(listOf(AuthenticationFailureReason.HARDWARE_UNAVAILABLE), failures)
        assertEquals(0, successes)
        start()
        assertEquals(second.deviceName, captures.last())
        assertEquals(1, successes)
    }

    @Test fun detachedCameraCannotBeReplacedBetweenGrantAndCapture() {
        shadowOf(requireNotNull(AndroidContext.appInstance)).grantPermissions(Manifest.permission.CAMERA)
        val first = webcam()
        val second = webcam(name = "/dev/bus/usb/001/003")
        shadowOf(usb).addOrUpdateUsbDevice(first, true)
        shadowOf(usb).addOrUpdateUsbDevice(second, true)
        val provider = RealCameraProvider(app)
        val preparations = FaceCameraPreparations()
        fun prepare() {
            val attempt = preparations.begin(provider)
            val selected = checkNotNull(provider.selectCaptureCamera())
            UvcPermissionRequest(app, checkNotNull(selected.usb), Runnable::run, object : PreparationCallback() {}) {
                assertEquals(UsbCameraAccess.GRANTED, it)
                assertTrue(preparations.confirm(attempt, selected))
            }.start()
            assertFalse(preparations.owns(attempt))
        }
        prepare()
        assertEquals(first, provider.selectCaptureCamera()?.usb?.current(usb))
        shadowOf(usb).removeUsbDevice(first)
        assertTrue(provider.isHardwareSupported())
        val handoff = checkNotNull(preparations.take())
        val replacement = checkNotNull(provider.selectCaptureCamera())
        assertEquals(second, replacement.usb?.current(usb))
        assertFalse(handoff.permits(provider, replacement))
        assertNull(preparations.take())

        prepare()
        assertTrue(checkNotNull(preparations.take()).permits(provider, provider.selectCaptureCamera()))
    }

    @Test fun latePermissionCannotApproveAReplacementOrAnUnfinishedCapture() {
        shadowOf(usb).addOrUpdateUsbDevice(webcam(), true)
        val provider = RealCameraProvider(app)
        val source = checkNotNull(provider.selectCaptureCamera())
        val preparations = FaceCameraPreparations()
        val first = preparations.begin(provider)
        val second = preparations.begin(provider)
        assertFalse(preparations.confirm(first, source))
        assertFalse(checkNotNull(preparations.take()).permits(provider, source))
        assertFalse(preparations.confirm(second, source))

        assertTrue(preparations.confirm(preparations.begin(provider), source))
        preparations.invalidate()
        assertFalse(checkNotNull(preparations.take()).permits(provider, source))
    }

    @Test fun usbOnlyWebcamIsDiscoverableWithoutOpeningOrTrustingIt() {
        val device = webcam()
        shadowOf(usb).addOrUpdateUsbDevice(device, false)
        val camera = RealCameraProvider(app)
        assertTrue(camera.isHardwareCapabilityAvailable())
        assertFalse(camera.reportsTrustedCapture())
        assertFalse(usb.hasPermission(device))
        shadowOf(usb).removeUsbDevice(device)
        assertFalse(camera.isHardwareSupported())
    }

    @Test fun camera2AlwaysWinsAndAnUnpluggedFrontCameraCannotPromoteUsb() {
        val manager = shadowOf(app.getSystemService(CameraManager::class.java)!!)
        val front = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(front).apply {
            set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_FRONT)
            set(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL)
            set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
                StreamConfigurationMapBuilder.newBuilder().addOutputSize(ImageFormat.YUV_420_888, Size(640, 480)).build())
        }
        shadowOf(usb).addOrUpdateUsbDevice(webcam(), true)
        manager.addCamera("front", front)
        val provider = RealCameraProvider(app)
        val first = checkNotNull(provider.selectCaptureCamera())
        assertTrue(first.trusted)
        assertNull(first.usb)
        val preparations = FaceCameraPreparations()
        assertTrue(preparations.confirm(preparations.begin(provider), first))
        manager.removeCamera("front")
        val second = checkNotNull(provider.selectCaptureCamera())
        assertFalse(checkNotNull(preparations.take()).permits(provider, second))
        assertNotNull(second.usb)
        assertFalse(second.trusted)
        assertFalse(provider.reportsTrustedCapture())
    }

    @Test fun usbOnlyFaceRouteKeepsCameraDenialsAndRechecksOnDetach() {
        val device = webcam()
        shadowOf(usb).addOrUpdateUsbDevice(device, false)
        val runtime = SoftwareBiometricRuntime(555, TensorFlowFaceUnlockManager(app), null, 0)
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_FACE, runtime, null, Runnable::run, Runnable::run)
        val route = SelectedBiometricRoute(BiometricType.BIOMETRIC_FACE, BiometricProviderType.SOFTWARE,
            false, listOf(Manifest.permission.CAMERA), module = module)
        for (stage in SensorCheckStage.entries) {
            val pass = BiometricSensorAccess(stage, readCamera = { SensorAccess.UNAVAILABLE })
            assertFalse(pass.blocks(module))
            assertFalse(pass.blocksInitialPreparation(runtime, hasVoiceInput = false))
            assertNull(pass.denial(route))
            assertEquals(stage == SensorCheckStage.CAPTURE, pass.requiresResumedHost)
            for (blocked in listOf(SensorAccess.POLICY, SensorAccess.APP_OP_DENIED, SensorAccess.DISABLED)) {
                assertEquals(blocked, BiometricSensorAccess(stage, { blocked }).denial(route)?.access)
            }
        }
        val capture = SensorCheckStage.CAPTURE
        assertEquals(SensorAccess.PERMISSION_REQUIRED,
            BiometricSensorAccess(capture, { SensorAccess.PERMISSION_REQUIRED }).denial(route)?.access)
        shadowOf(usb).removeUsbDevice(device)
        assertEquals(SensorAccess.UNAVAILABLE,
            BiometricSensorAccess(capture, { SensorAccess.UNAVAILABLE }).denial(route)?.access)
    }

    @Test fun usbCaptureCannotAuthorizeUnderDefaultPolicy() {
        val device = webcam()
        shadowOf(usb).addOrUpdateUsbDevice(device, true)
        val manager = TensorFlowFaceUnlockManager(app)
        assertTrue(manager.hasDirectCamera())
        val profile = manager.securityProfile
        assertFalse(manager.trustedCaptureForAuthentication)
        assertFalse(BiometricTrustPolicy().permitsAuthentication(BiometricType.BIOMETRIC_FACE, false, profile, false))
        assertTrue(BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY)
            .permitsAuthentication(BiometricType.BIOMETRIC_FACE, false, profile, false))
        val source = RealCameraProvider(app).selectCaptureCamera()!!
        assertEquals(device, source.usb!!.current(usb))
        shadowOf(usb).addOrUpdateUsbDevice(webcam(product = 4), true)
        assertNull(source.usb.current(usb))
    }

    @Test fun usbModesExcludeOversizedUnsupportedAndLowResolutionFrames() {
        val valid = StreamMode(StreamFormat.MJPEG, 640, 480, 30)
        val invalid = listOf(valid.copy(width = 320), valid.copy(height = 360), valid.copy(width = Int.MAX_VALUE),
            valid.copy(fps = 0), valid.copy(format = StreamFormat.OTHER))
        assertNull(chooseUvcMode(invalid))
        assertEquals(valid, chooseUvcMode(invalid + valid.copy(width = 1280, height = 720) + valid))
    }

    @Test fun rgbxRowsSkipPaddingAndRejectTruncation() {
        val buffer = ByteBuffer.wrap(byteArrayOf(-1, 0, 0, -1, 9, 8, 7, 6, 0, 0, -1, -1))
        val bitmap = copyUsbPixels(buffer, 1, 2, 8)
        try {
            assertEquals(Color.RED, bitmap.getPixel(0, 0))
            assertEquals(Color.BLUE, bitmap.getPixel(0, 1))
        } finally { bitmap.recycle() }
        assertThrows(IllegalArgumentException::class.java) { copyUsbPixels(buffer, 1, 3, 8) }
        assertThrows(IllegalArgumentException::class.java) { copyUsbPixels(buffer, 1, 2, 3) }
    }

    @Test fun grantIsReadFromThePinnedDeviceAndCancellationRevokesTheWait() {
        val device = webcam()
        shadowOf(usb).addOrUpdateUsbDevice(device, false)
        shadowOf(requireNotNull(AndroidContext.appInstance)).grantPermissions(Manifest.permission.CAMERA)
        val results = mutableListOf<UsbCameraAccess>()
        lateinit var cancellation: Runnable
        val callback = object : PreparationCallback() {
            override fun onAwaitingUserAction(timeoutMillis: Long, cancel: Runnable): Boolean {
                cancellation = cancel
                return true
            }
        }
        val target = checkNotNull(UvcAttachment.find(app))
        fun request() = UvcPermissionRequest(app, target, Runnable::run, callback, results::add).apply { start() }
        val platform = shadowOf(usb) as Usb
        // ContextCompat protects non-exported receivers with the merged signature permission on API 28.
        val privateReceiver = "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        val signature = app.packageManager.getPermissionInfo(privateReceiver, 0)
        assertEquals(android.content.pm.PermissionInfo.PROTECTION_SIGNATURE, signature.protection)
        shadowOf(app).grantPermissions(privateReceiver)
        request()
        assertEquals(emptyList<UsbCameraAccess>(), results)
        platform.reply.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(UsbCameraAccess.DENIED), results)
        request()
        cancellation.run()
        request()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertEquals(UsbCameraAccess.UNAVAILABLE, results.last())
        request()
        shadowOf(usb).addOrUpdateUsbDevice(device, true)
        platform.reply.send()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(32))
        assertEquals(listOf(UsbCameraAccess.DENIED, UsbCameraAccess.CANCELLED,
            UsbCameraAccess.UNAVAILABLE, UsbCameraAccess.GRANTED), results)
    }

    @Test fun outputOnlyVideoDeviceIsNotACamera() {
        shadowOf(usb).addOrUpdateUsbDevice(webcam(UsbConstants.USB_DIR_OUT), true)
        assertFalse(RealCameraProvider(app).isHardwareSupported())
    }
}
