package dev.skomlach.biometric.compat.utils

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.os.Process
import android.os.UserManager
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SensorPrivacyCheckTest {
    private val context get() = AndroidContext.appContext

    @Before
    fun useCurrentSandboxServices() {
        // AndroidContext retains the process Application. Robolectric replaces its services per test.
        val current = RuntimeEnvironment.getApplication()
        val cached = requireNotNull(AndroidContext.appInstance)
        if (current !== cached) {
            for (name in listOf(Context.CAMERA_SERVICE, Context.APP_OPS_SERVICE, Context.DEVICE_POLICY_SERVICE,
                Context.AUDIO_SERVICE, Context.USER_SERVICE)) {
                shadowOf(cached).setSystemService(name, current.getSystemService(name))
            }
        }
    }

    @Test
    fun emptyCameraListIsNeitherAnActiveUserNorAPrivacyToggle() {
        assertTrue(context.getSystemService(CameraManager::class.java)!!.cameraIdList.isEmpty())
        assertFalse(SensorPrivacyCheck.isCameraInUse())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.denyPermissions(Manifest.permission.CAMERA)
        assertFalse(SensorPrivacyCheck.isCameraUnavailable())
        assertTrue(SensorPrivacyCheck.isCameraCaptureBlocked())
        app.grantPermissions(Manifest.permission.CAMERA)
        assertTrue(SensorPrivacyCheck.isCameraUnavailable())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        assertFalse(SensorPrivacyCheck.isCameraCaptureBlocked())
    }

    @Test
    @Config(shadows = [Recorder::class, Recording::class])
    fun onlySilencedClientIsBlockedAndRecordingStatusCanRecover() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val recorder = Shadow.newInstanceOf(AudioRecord::class.java)
        Recorder.config = null
        assertFalse(SensorPrivacyCheck.isRecordingBlocked(recorder))
        Recorder.config = Shadow.newInstanceOf(AudioRecordingConfiguration::class.java)
        Recording.silenced = true
        assertTrue(SensorPrivacyCheck.isRecordingBlocked(recorder))
        assertEquals(SensorAccess.SILENCED, SensorPrivacyCheck.microphoneAccess(recorder))
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        Recording.silenced = false
        assertFalse(SensorPrivacyCheck.isRecordingBlocked(recorder))
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(SensorPrivacyCheck.isRecordingBlocked(recorder))
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
    }

    @Implements(AudioRecord::class)
    class Recorder {
        companion object {
            var config: AudioRecordingConfiguration? = null
        }

        @Implementation
        fun getActiveRecordingConfiguration(): AudioRecordingConfiguration? = config
    }

    @Implements(AudioRecordingConfiguration::class)
    class Recording {
        companion object {
            var silenced = false
        }

        @Implementation
        fun isClientSilenced(): Boolean = silenced
    }

    @Test
    @Config(shadows = [ForegroundOps::class])
    fun backgroundEvaluationIsNotEvidenceOfMuteAndAnOemFailureDoesNotHideOtherSignals() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO
        )
        assertEquals(SensorAccess.FOREGROUND_REQUIRED, SensorPrivacyCheck.cameraAccess())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        assertTrue(SensorPrivacyCheck.isCameraCaptureBlocked())
        assertEquals(SensorAccess.UNKNOWN, SensorPrivacyCheck.microphoneAccess())
        val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
        audio.isMicrophoneMute = true
        assertEquals(SensorAccess.MUTED, SensorPrivacyCheck.microphoneAccess())
        audio.isMicrophoneMute = false
    }

    @Implements(AppOpsManager::class)
    @Suppress("UNUSED_PARAMETER")
    class ForegroundOps {
        @Implementation
        fun checkOpNoThrow(op: String, uid: Int, pkg: String): Int {
            if (op == AppOpsManager.OPSTR_RECORD_AUDIO) throw SecurityException()
            return AppOpsManager.MODE_IGNORED
        }

        @Implementation
        fun unsafeCheckOpRawNoThrow(op: String, uid: Int, pkg: String) = AppOpsManager.MODE_FOREGROUND
    }

    @Test
    @Config(shadows = [CameraFailure::class])
    fun cameraServiceDistinguishesDisabledBusyAndDisconnectedWithoutStickyDenials() {
        CameraFailure.reason = CameraAccessException.CAMERA_DISABLED
        assertTrue(SensorPrivacyCheck.isCameraBlocked())
        assertFalse(SensorPrivacyCheck.isCameraInUse())
        for (reason in listOf(CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE)) {
            CameraFailure.reason = reason
            assertFalse(SensorPrivacyCheck.isCameraBlocked())
            assertTrue(SensorPrivacyCheck.isCameraInUse())
            assertTrue(SensorPrivacyCheck.isCameraUnavailable(includeBusy = true))
            assertFalse(SensorPrivacyCheck.isCameraUnavailable())
        }
        CameraFailure.reason = CameraAccessException.CAMERA_DISCONNECTED
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        assertFalse(SensorPrivacyCheck.isCameraInUse())
        CameraFailure.reason = null
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA)
        assertFalse(SensorPrivacyCheck.isCameraUnavailable())
    }

    @Implements(CameraManager::class)
    class CameraFailure {
        companion object {
            var reason: Int? = CameraAccessException.CAMERA_DISABLED
        }

        @Implementation
        fun getCameraIdList(): Array<String> {
            reason?.let { throw CameraAccessException(it) }
            return arrayOf("external", "front")
        }

        @Implementation
        fun getCameraCharacteristics(id: String): CameraCharacteristics {
            if (id == "external") throw CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED)
            return ShadowCameraCharacteristics.newCameraCharacteristics()
        }
    }

    @Test
    @Config(sdk = [35])
    fun workProfileAndDisabledToggleControlsAreNotProofOfMute() {
        val users = shadowOf(context.getSystemService(UserManager::class.java))
        users.setManagedProfile(true)
        users.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_UNMUTE_MICROPHONE, true)
        users.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_CAMERA_TOGGLE, true)
        users.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_MICROPHONE_TOGGLE, true)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        users.setManagedProfile(false)
        assertTrue(SensorPrivacyCheck.isMicrophoneBlocked())
    }

    @Test
    fun cameraPolicyAppliesBeforePermissionAndClearsWithoutRestart() {
        val admin = ComponentName(context.packageName, "Admin")
        val policy = requireNotNull(context.getSystemService(DevicePolicyManager::class.java))
        shadowOf(policy).setActiveAdmin(admin)
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.CAMERA)
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        policy.setCameraDisabled(admin, true)
        assertTrue(SensorPrivacyCheck.isCameraBlocked())
        policy.setCameraDisabled(admin, false)
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
    }

    @Test
    @Config(sdk = [29, 35])
    fun cameraAppOpIsCheckedOnlyWithPermissionAndNeverCached() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val ops = shadowOf(context.getSystemService(AppOpsManager::class.java))
        fun setMode(mode: Int) {
            ops.setMode(AppOpsManager.OPSTR_CAMERA, Process.myUid(), context.packageName, mode)
        }
        app.denyPermissions(Manifest.permission.CAMERA)
        setMode(AppOpsManager.MODE_IGNORED)
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        app.grantPermissions(Manifest.permission.CAMERA)
        assertTrue(SensorPrivacyCheck.isCameraBlocked())
        setMode(AppOpsManager.MODE_ALLOWED)
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
    }

    @Test
    fun microphoneMuteAndAdminRestrictionAreIndependentOfCameraAndPermission() {
        val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
        val users = shadowOf(context.getSystemService(UserManager::class.java))
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        audio.isMicrophoneMute = true
        assertTrue(SensorPrivacyCheck.isMicrophoneBlocked())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        audio.isMicrophoneMute = false
        users.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_UNMUTE_MICROPHONE, true)
        assertTrue(SensorPrivacyCheck.isMicrophoneBlocked())
        users.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_UNMUTE_MICROPHONE, false)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
    }

    @Test
    @Config(sdk = [29, 35])
    fun audioAppOpRequiresAGrantAndOnlyExplicitDenialsBlock() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        val ops = shadowOf(context.getSystemService(AppOpsManager::class.java))
        fun setMode(mode: Int) {
            ops.setMode(AppOpsManager.OPSTR_RECORD_AUDIO, Process.myUid(), context.packageName, mode)
        }
        app.denyPermissions(Manifest.permission.RECORD_AUDIO)
        setMode(AppOpsManager.MODE_ERRORED)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        app.grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(SensorPrivacyCheck.isMicrophoneBlocked())
        assertFalse(SensorPrivacyCheck.isCameraBlocked())
        setMode(AppOpsManager.MODE_DEFAULT)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        setMode(AppOpsManager.MODE_IGNORED)
        assertTrue(SensorPrivacyCheck.isMicrophoneBlocked())
        setMode(AppOpsManager.MODE_ALLOWED)
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
    }
}
