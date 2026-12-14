package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.IFrameProvider
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, qualifiers = "en")
class FaceChallengeInvalidFrameTest {
    private val managerClass = TensorFlowFaceUnlockManager::class.java
    private fun field(name: String) = managerClass.getDeclaredField(name).apply { isAccessible = true }

    @Test fun unusableFrameDiscardsPartialChallengeBeforeSameIdentityCanContinue() =
        assertChallengeRestarted(listOf(FaceChallengeAction.CENTER, FaceChallengeAction.LEFT), 1)

    @Test fun unusableFrameDiscardsCompletedChallengeBeforeSameIdentityCanReuseIt() =
        assertChallengeRestarted(emptyList(), 0)

    private fun withManager(permanentAfter: Int = 3, test: (TensorFlowFaceUnlockManager) -> Unit) {
        val originalConfig = field("config").get(null) as TensorFlowFaceConfig
        @Suppress("UNCHECKED_CAST")
        val cache = SharedPreferenceProvider::class.java.getDeclaredField("protectedPreferencesCache")
            .apply { isAccessible = true }.get(null) as ConcurrentMap<String, SharedPreferences>
        val context = RuntimeEnvironment.getApplication()
        val namespace = TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME
        val originalPrefs = cache.put(namespace, context.getSharedPreferences("face-invalid-frame", Context.MODE_PRIVATE))
        try {
            TensorFlowFaceUnlockManager.setTensorFlowFaceConfig(TensorFlowFaceConfig(
                faceChallengeEnabled = true, forceDeviceClass = DevicePerformanceClass.MID_RANGE,
                allowAdaptiveDeviceTuning = false, maxFailedAttemptsBeforeLockout = 2,
                maxTemporaryLockoutsBeforePermanent = permanentAfter))
            test(TensorFlowFaceUnlockManager(context))
        } finally {
            TensorFlowFaceUnlockManager.setTensorFlowFaceConfig(originalConfig)
            if (originalPrefs == null) cache.remove(namespace) else cache[namespace] = originalPrefs
        }
    }

    @Test fun mismatchKeepsCaptureOpenUntilTheLockoutThreshold() =
        assertLockoutSurvivesFrameLoss(spoof = false)

    @Test fun spoofAfterMismatchStopsCaptureEvenWhenFrameIsLostDuringCommit() =
        assertLockoutSurvivesFrameLoss(spoof = true)

    @Test fun permanentSpoofLockoutAlsoSurvivesFrameLoss() =
        assertLockoutSurvivesFrameLoss(spoof = true, permanent = true)

    @Test fun firstSpoofStopsCaptureEvenIfTheFaceLeavesDuringTheAttemptWrite() = withManager { manager ->
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        field("frameSession").set(manager, session)
        field("frameTicket").set(manager, checkNotNull(session.acquireFrame()))
        val active = field("isSessionActive").get(manager) as AtomicBoolean
        active.set(true)
        val errors = mutableListOf<Int>()
        field("authCallback").set(manager, object : AbstractSoftwareBiometricManager.AuthenticationCallback() {
            override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) { errors.add(errMsgId) }
        })
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("face-invalid-frame", Context.MODE_PRIVATE)
        val gap = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> session.discontinue() }
        prefs.registerOnSharedPreferenceChangeListener(gap)
        try {
            managerClass.getDeclaredMethod("handleSpoofFailure").apply { isAccessible = true }.invoke(manager)
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(gap)
        }
        assertEquals(1, prefs.getInt("failed_attempts", 0))
        assertEquals(listOf(SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED), errors)
        assertFalse(active.get())
    }

    private fun assertLockoutSurvivesFrameLoss(spoof: Boolean, permanent: Boolean = false) =
        withManager(permanentAfter = if (permanent) 1 else 3) { manager ->
            var failures = 0
            val errors = mutableListOf<Int>()
            val session = FaceCaptureSession(SoftwareBiometricWorkSession())
            var hardwareChecks = 0
            val provider = object : IFrameProvider {
                override fun isHardwareSupported(): Boolean {
                    hardwareChecks++
                    return true
                }
                override fun start(
                    faceDetector: FaceDetector,
                    frameListener: (Bitmap, List<Face>) -> Unit,
                    errorListener: (Int, String) -> Unit
                ) = Unit
                override fun stop() = Unit
            }
            field("frameProvider").set(manager, provider)
            field("frameSession").set(manager, session)
            field("frameTicket").set(manager, checkNotNull(session.acquireFrame()))
            val active = field("isSessionActive").get(manager) as AtomicBoolean
            active.set(true)
            field("authCallback").set(manager, object : AbstractSoftwareBiometricManager.AuthenticationCallback() {
                override fun onAuthenticationFailed() { failures++ }
                override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) { errors.add(errMsgId) }
            })
            val mismatch = managerClass.getDeclaredMethod("handleMismatch", Float::class.javaPrimitiveType)
                .apply { isAccessible = true }
            mismatch.invoke(manager, 1.01f)
            assertEquals(1, failures)
            assertTrue(errors.isEmpty())
            assertTrue(active.get())
            assertEquals(0, hardwareChecks)
            assertTrue(managerClass.getDeclaredMethod("isErrorActive").apply { isAccessible = true }.invoke(manager) as Boolean)

            // Invalidate the inference ticket exactly as the second failure reaches persistent storage.
            session.releaseFrame()
            val ticket = checkNotNull(session.acquireFrame())
            field("frameTicket").set(manager, ticket)
            val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("face-invalid-frame", Context.MODE_PRIVATE)
            val gap = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> session.discontinue() }
            prefs.registerOnSharedPreferenceChangeListener(gap)
            try {
                if (spoof) {
                    managerClass.getDeclaredMethod("handleSpoofFailure")
                        .apply { isAccessible = true }.invoke(manager)
                } else {
                    mismatch.invoke(manager, 1.01f)
                }
            } finally {
                prefs.unregisterOnSharedPreferenceChangeListener(gap)
            }
            assertFalse(session.owns(ticket))
            assertEquals(0, hardwareChecks)
            val expected = if (permanent) AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
                else AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT
            assertEquals(1, failures)
            assertEquals(listOf(expected), errors)
            assertEquals(expected, manager.getLockoutError())
            assertFalse(active.get())
        }

    private fun assertChallengeRestarted(actions: List<FaceChallengeAction>, index: Int) = withManager { manager ->
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            (field("faceChallengeIdentity").get(manager) as FaceChallengeIdentityBinding).update("alice")
            field("faceChallengeActions").set(manager, actions)
            field("faceChallengeIndex").setInt(manager, index)
            // A real tiny MLKit face takes the production InvalidFace branch before crop/inference/camera.
            val faceConstructor = Face::class.java.constructors.single { it.parameterTypes[0].simpleName == "zzow" }
            val payload = faceConstructor.parameterTypes[0].constructors.single().newInstance(
                1, Rect(0, 0, 1, 1), 0f, -12f, 0f, 0f, 0f, 0f, 0f, emptyList<Any>(), emptyList<Any>())
            val face = faceConstructor.newInstance(payload, null) as Face
            assertEquals(-12f, face.headEulerAngleY, 0f)
            managerClass.getDeclaredMethod("processFaces", Bitmap::class.java, List::class.java)
                .apply { isAccessible = true }.invoke(manager, bitmap, listOf(face))
            val satisfied = managerClass.getDeclaredMethod("isFaceChallengeSatisfied", Face::class.java)
                .apply { isAccessible = true }.invoke(manager, face) as Boolean
            assertFalse("A valid identity must restart CENTER after an unusable frame", satisfied)
            assertEquals(0, field("faceChallengeIndex").getInt(manager))
            assertEquals(FaceChallengeAction.CENTER, (field("faceChallengeActions").get(manager) as List<*>).first())
        } finally {
            bitmap.recycle()
        }
    }
}
