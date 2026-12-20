package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Size
import com.google.mlkit.vision.face.FaceDetector
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.TFLiteObjectDetectionAPIModel
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.TensorFlowFaceUnlockManager
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.custom.face.tf.R
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RealCameraProviderLifecycleTest {
    @Test
    fun exposureDoesNotRequireAutofocusAndCannotEnableItOnAFixedLens() {
        val fixed = continuousFaceFocus(0f, intArrayOf(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
        val options = checkNotNull(faceCameraOptions(true, fixed, 1, 1))
        assertEquals(null, options.focusMode)
        assertFalse(options.meterFocus)
        assertTrue(options.meterExposure)
        assertEquals(null, faceCameraOptions(true, fixed, 1, 0))
        assertEquals(null, faceCameraOptions(true, null, null, null))
        val mode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        assertEquals(null, faceCameraOptions(false, mode, 1, 1))
        assertEquals(null, faceCameraOptions(false, null, null, 1))
        val afOnly = checkNotNull(faceCameraOptions(true, mode, 1, null))
        assertEquals(mode, afOnly.focusMode)
        assertTrue(afOnly.meterFocus)
        assertFalse(afOnly.meterExposure)
        assertEquals(mode, faceCameraOptions(true, mode, 0, 0)?.focusMode)
    }

    @Test
    fun onlyConsecutiveFailuresOfTheCurrentRepeatingRequestCanRestorePreview() {
        val recovery = FacePreviewRecovery()
        recovery.submitted(0)
        repeat(2) { assertFalse(recovery.failed(0)) }
        recovery.submitted(2)
        repeat(4) { assertFalse(recovery.failed(0)) }
        repeat(2) { assertFalse(recovery.failed(2)) }
        recovery.completed(2)
        repeat(2) { assertFalse(recovery.failed(2)) }
        recovery.completed(1) // A late one-shot AF cancel cannot reset the repeating sequence.
        assertTrue(recovery.failed(2))
        recovery.completed(2)
        repeat(6) { assertFalse(recovery.failed(2)) }
        val baseline = FacePreviewRecovery()
        repeat(3) { assertFalse(baseline.failed(-1)) }
        baseline.submitted(3)
        repeat(2) { assertFalse(baseline.failed(3)) }
        assertTrue(baseline.failed(3))
        repeat(3) { assertFalse(baseline.failed(3)) }
    }

    private fun withCameraPermission(granted: Boolean, test: () -> Unit) {
        val app = requireNotNull(AndroidContext.appInstance)
        val previous = app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        fun setPermission(enabled: Boolean) {
            if (enabled) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            else shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        }
        try {
            setPermission(granted)
            test()
        } finally {
            setPermission(previous)
        }
    }

    @Test
    fun restoredPreviewReportsRepeatedCameraFailureAfterItsFirstAdmittedImage() = withCameraPermission(true) {
        val provider = RealCameraProvider(AndroidContext.appContext)
        val handler = Handler(Looper.getMainLooper())
        val session = Shadow.newInstanceOf("android.hardware.camera2.impl.CameraCaptureSessionImpl") as CameraCaptureSession
        val request = Shadow.newInstanceOf(CaptureRequest::class.java)
        val controls = FaceCameraControls(session, handler, Shadow.newInstanceOf(CaptureRequest.Builder::class.java),
            FaceCameraOptions(null, false, true), ShadowCameraCharacteristics.newCameraCharacteristics(), false
        ) { error("Already restored") }
        val reader = ImageReader.newInstance(32, 32, PixelFormat.RGBA_8888, 2)
        val detector = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FaceDetector::class.java)) { _, _, _ ->
            error("The test frame has no ML Kit payload")
        } as FaceDetector
        val errors = mutableListOf<Int>()
        val onError: (Int, String) -> Unit = { code, _ -> errors += code }
        ReflectionHelpers.setField(provider, "onError", onError)
        ReflectionHelpers.setField(provider, "backgroundHandler", handler)
        ReflectionHelpers.setField(provider, "captureSession", session)
        ReflectionHelpers.setField(provider, "warmup", FaceCameraWarmup(controls))
        ReflectionHelpers.setField(provider, "imageReader", reader)
        ReflectionHelpers.setField(provider, "imageLifetime", FrameResourceLifetime { reader.close() })
        ReflectionHelpers.setField(provider, "mlKitDetector", detector)
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(provider, "restorePreview",
                ClassParameter.from(CameraCaptureSession::class.java, session),
                ClassParameter.from(FaceCameraControls::class.java, controls),
                ClassParameter.from(CaptureRequest::class.java, request))
            val restored = ReflectionHelpers.getField<FaceCameraWarmup>(provider, "warmup")
            assertEquals(null, restored.controls)
            restored.update(null, null, null)
            val surface = reader.surface
            surface.unlockCanvasAndPost(surface.lockCanvas(null))
            provider.onImageAvailable(reader)
            assertTrue(ReflectionHelpers.getField<Boolean>(restored, "finished"))
            val failure = Shadow.newInstanceOf(CaptureFailure::class.java).apply {
                ReflectionHelpers.setField(this, "mReason", CaptureFailure.REASON_ERROR)
                ReflectionHelpers.setField(this, "mDropped", true)
                // ShadowCameraCaptureSessionImpl returns sequence 1 for a repeating request.
                ReflectionHelpers.setField(this, "mSequenceId", 1)
            }
            repeat(2) { restored.onCaptureFailed(session, request, failure) }
            assertTrue(errors.isEmpty())
            repeat(4) { restored.onCaptureFailed(session, request, failure) }
            assertEquals(listOf(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE), errors)
        } finally {
            provider.stop()
        }
    }

    @Test
    fun rejectedRegionResubmitsPreviewExactlyOnceAndDoesNotMaskRestoreFailure() {
        val requests = mutableListOf<String>()
        assertTrue(tryFaceMetering({ requests.add("restore") }) { requests.add("accepted") })
        assertFalse(tryFaceMetering({ requests.add("restore") }) {
            requests.add("rejected")
            throw IllegalArgumentException()
        })
        assertEquals(listOf("accepted", "rejected", "restore"), requests)
        val failure = runCatching {
            tryFaceMetering({ error("closed") }) { throw IllegalArgumentException() }
        }
        assertEquals("closed", failure.exceptionOrNull()?.message)
    }

    @Test
    fun continuousFocusNeedsACompatibleLensAndMode() {
        val picture = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        val video = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        assertEquals(null, continuousFaceFocus(0f, intArrayOf(picture)))
        assertEquals(null, continuousFaceFocus(5f, intArrayOf(0, 1)))
        assertEquals(null, continuousFaceFocus(null, null))
        assertEquals(picture, continuousFaceFocus(5f, intArrayOf(0, 1, 2, picture, video)))
        assertEquals(video, continuousFaceFocus(null, intArrayOf(0, video)))
    }

    @Test
    fun preserveKnownGoodFixedFocusStreamsAndOnlyUpgradeSmallFastAutofocusStreams() {
        val small = Size(960, 720)
        val reference = Size(1024, 768)
        val detail = Size(1440, 1080)
        val wide = Size(1280, 720)
        val sizes = listOf(small, wide, detail, Size(1920, 1080), Size(1600, 1200))
        val sensor = Rect(0, 0, 4208, 3120)
        assertEquals(small, chooseFacePreviewSize(sizes, sensor))
        assertEquals(reference, chooseFacePreviewSize(sizes + reference, sensor))
        assertEquals(reference, detailedFacePreview(sizes + reference, reference) { 33_333_333L })
        assertEquals(detail, detailedFacePreview(sizes, small) { 33_333_332L })
        assertEquals(small, detailedFacePreview(sizes, small) { if (it == detail) 50_000_000L else 33_333_333L })
        assertEquals(small, detailedFacePreview(sizes, small) { 0L })
        assertEquals(small, detailedFacePreview(sizes, small) { throw IllegalArgumentException() })
        assertEquals(wide, detailedFacePreview(sizes, wide) { 33_333_333L })
        assertEquals(small, detailedFacePreview(sizes - detail, small) { 33_333_333L })
    }

    @Test
    fun focusMayDelayUnstableStartupButCannotAddToTheExistingTimeBudget() {
        val startup = FaceCameraWarmup()
        startup.update(null, null, 10L, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN)
        assertFalse(startup.acceptsFrame(10L, 0L))
        startup.update(null, null, 20L, CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED)
        assertFalse(startup.acceptsFrame(20L, 200L))
        startup.update(null, null, 30L, CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED)
        assertFalse(startup.acceptsFrame(20L, 225L))
        assertTrue(startup.acceptsFrame(30L, 230L))
        val stuck = FaceCameraWarmup()
        stuck.update(null, null, 1L, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN)
        assertFalse(stuck.acceptsFrame(1L, 0L))
        assertTrue(stuck.acceptsFrame(2L, 500L))
    }

    @Test
    fun meterOnlyStableSubjectsAndBoundRecoveryForStuckFocus() {
        val state = FaceMeteringState()
        val area = Rect(100, 200, 400, 500)
        val shifted = Rect(110, 210, 410, 510)
        val second = Rect(800, 200, 1100, 500)
        assertEquals(null, state.update(area, 0))
        assertEquals(null, state.update(second, 70))
        assertEquals(null, state.update(area, 130))
        assertEquals(MeteringChange.METER, state.update(shifted, 200))
        assertEquals(null, state.update(area, 500))
        assertEquals(null, state.update(area, 1300))
        state.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, 1300)
        assertEquals(null, state.update(area, 1700))
        assertEquals(null, state.update(area, 2100))
        assertEquals(null, state.update(area, 2400))
        assertEquals(MeteringChange.REFOCUS, state.update(area, 2600))
        assertEquals(null, state.update(area, 2700))
        state.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, 2900)
        assertEquals(null, state.update(area, 6000))
        assertEquals(null, state.update(null, 6100))
        assertEquals(MeteringChange.CLEAR, state.update(null, 7000))
        assertEquals(null, state.update(null, 8000))
    }

    @Test
    fun initialLensScanSuppressesOnlyTransientFeedbackAndDoesNotRestartTheLensPrematurely() {
        val state = FaceMeteringState()
        assertFalse(state.initialScan(0L))
        val area = Rect(100, 100, 350, 350)
        for (time in 0L..1800L step 200) {
            state.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, time)
            assertTrue(state.initialScan(time))
            assertTrue(state.update(area, time) != MeteringChange.REFOCUS)
        }
        assertFalse(state.initialScan(2000))
        state.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, 2100)
        assertEquals(null, state.update(area, 2300))
        val quicklyFocused = FaceMeteringState()
        quicklyFocused.focus(CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, 0)
        quicklyFocused.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, 100)
        assertFalse(quicklyFocused.initialScan(100))
    }

    @Test
    fun unresolvedFocusCanOnlyRestartTwicePerCameraSession() {
        val state = FaceMeteringState()
        val area = Rect(100, 200, 400, 500)
        val changes = (0L..12_000L step 200L).mapNotNull { now ->
            state.focus(CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, now)
            state.update(area, now)
        }
        assertEquals(listOf(MeteringChange.METER, MeteringChange.REFOCUS, MeteringChange.REFOCUS), changes)
    }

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
    fun usbHostAndFeatureFlagsDoNotProvideACaptureCamera() {
        val context = RuntimeEnvironment.getApplication()
        val features = shadowOf(context.packageManager)
        features.setSystemFeature(PackageManager.FEATURE_USB_HOST, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL, true)
        val provider = RealCameraProvider(context)
        assertFalse(provider.isHardwareCapabilityAvailable())
        assertFalse(provider.isHardwareSupported())
        assertFalse(provider.reportsTrustedCapture())
    }

    @Test
    fun missingCameraDoesNotCreateOrMaskAStoredLockout() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TensorFlowFaceUnlockManager(context)
        val cache = ReflectionHelpers.getStaticField<ConcurrentMap<String, SharedPreferences>>(
            SharedPreferenceProvider::class.java, "protectedPreferencesCache")
        val namespace = TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME
        val prefs = context.getSharedPreferences("face-camera-lockout", Context.MODE_PRIVATE)
        val previous = cache.put(namespace, prefs)
        val worker = ReflectionHelpers.getStaticField<Executor>(TensorFlowFaceUnlockManager::class.java, "worker")
        fun checkError(expected: Int, message: Int) {
            assertEquals(expected, manager.getLockoutError())
            val errors = mutableListOf<Pair<Int, String>>()
            manager.authenticate(null, 0, null, object : AbstractSoftwareBiometricManager.AuthenticationCallback() {
                override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
                    errors += errMsgId to errString.toString()
                }
            }, null, null)
            val completed = CountDownLatch(1)
            worker.execute { completed.countDown() }
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(expected to context.getString(message)), errors)
        }
        try {
            checkError(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                R.string.biometriccompat_tf_face_help_model_error_generic)
            prefs.edit().putLong("lockout_end_timestamp", Long.MAX_VALUE).commit()
            checkError(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
                R.string.biometriccompat_tf_face_help_too_many_attempts_try_later)
            prefs.edit().putInt("permanent_lockout_count", Int.MAX_VALUE).commit()
            checkError(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
                R.string.biometriccompat_tf_face_help_too_many_attempts_permanent)
        } finally {
            manager.closeRuntime()
            if (previous == null) cache.remove(namespace) else cache[namespace] = previous
        }
    }

    @Test
    fun revokedAccessStopsOnlyTheCurrentReaderAndReportsOneTerminalError() = withCameraPermission(false) {
        val provider = RealCameraProvider(AndroidContext.appContext)
        val old = ImageReader.newInstance(32, 32, PixelFormat.RGBA_8888, 2)
        val current = ImageReader.newInstance(32, 32, PixelFormat.RGBA_8888, 2)
        val errors = mutableListOf<Int>()
        val onError: (Int, String) -> Unit = { code, _ -> errors += code }
        var closed = false
        try {
            ReflectionHelpers.setField(provider, "onError", onError)
            ReflectionHelpers.setField(provider, "imageReader", current)
            ReflectionHelpers.setField(provider, "imageLifetime", FrameResourceLifetime { closed = true })
            provider.onImageAvailable(old)
            assertFalse(closed)
            assertTrue(errors.isEmpty())
            provider.onImageAvailable(current)
            provider.onImageAvailable(current)
            assertTrue(closed)
            assertEquals(listOf(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE), errors)
        } finally {
            provider.stop()
            current.close()
            old.close()
        }
    }

    @Implements(CameraManager::class)
    class BusyCamera {
        @Implementation
        fun getCameraIdList(): Array<String> = throw CameraAccessException(CameraAccessException.CAMERA_IN_USE)
    }

    @Test
    @Config(sdk = [29], shadows = [BusyCamera::class])
    fun stoppingAnUnopenedProviderPreservesAnotherOwnersCameraUse() {
        val app = requireNotNull(AndroidContext.appInstance)
        val original = app.getSystemService(Context.CAMERA_SERVICE)
        val busy = RuntimeEnvironment.getApplication().getSystemService(Context.CAMERA_SERVICE)
        shadowOf(app).setSystemService(Context.CAMERA_SERVICE, busy)
        val provider = RealCameraProvider(AndroidContext.appContext)
        try {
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
        } finally {
            shadowOf(app).setSystemService(Context.CAMERA_SERVICE, original)
        }
    }
}
