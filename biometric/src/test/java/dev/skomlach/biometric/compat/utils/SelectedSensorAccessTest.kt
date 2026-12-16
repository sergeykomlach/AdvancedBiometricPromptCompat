package dev.skomlach.biometric.compat.utils

import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Process
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricSensorAccess
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_FACE
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_VOICE
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.common.contextprovider.AndroidContext
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingOps::class])
class SelectedSensorAccessTest {
    private val face = SelectedBiometricRoute(BIOMETRIC_FACE, BiometricProviderType.SOFTWARE, false, listOf(CAMERA))
    private val voice = SelectedBiometricRoute(BIOMETRIC_VOICE, BiometricProviderType.SOFTWARE, false, listOf(RECORD_AUDIO))
    private val context get() = AndroidContext.appContext
    private lateinit var ops: RecordingOps

    @Before fun setUp() {
        ops = RecordingOps.current()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(CAMERA, RECORD_AUDIO)
    }

    @Test fun sensorChecksDoNotAddJavaEntryPoints() {
        fun api(type: Class<*>) = type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
        assertEquals(listOf("isCameraBlocked", "isCameraInUse", "notifySelfCameraClosed", "notifySelfCameraOpened"),
            api(SensorPrivacyCheck::class.java).map { it.name }.sorted())
        assertEquals(listOf("authenticate", "setupBiometric"), api(BiometricPromptCompat::class.java)
            .map { it.name }.filter { it.startsWith("authenticate") || it.startsWith("setupBiometric") }.sorted())
    }

    @Test fun passiveDiscoveryAndCapturePollingNeverNoteAccess() {
        repeat(3) {
            val pass = BiometricSensorAccess()
            pass.blockedPermission(face)
            pass.blockedPermission(voice)
            SensorPrivacyCheck.isCameraBlocked()
            SensorPrivacyCheck.isCameraCaptureBlocked()
            SensorPrivacyCheck.isMicrophoneBlocked()
        }
        assertTrue(ops.notes.isEmpty())
    }

    @Test fun hardwareAndUnrelatedPermissionsNeverProbeAppSensors() {
        val sensors = BiometricSensorAccess()
        for (route in listOf(face, voice)) {
            assertNull(sensors.blockedPermission(route.copy(permissions = emptyList())))
            assertNull(sensors.blockedPermission(route.copy(usesBiometricPromptHardware = true)))
            assertNull(sensors.blockedPermission(route.copy(provider = BiometricProviderType.HARDWARE)))
        }
        assertTrue(ops.checks.isEmpty())
        assertTrue(ops.notes.isEmpty())
    }

    @Test
    @Config(sdk = [24, 29, 30, 31, 35])
    fun captureRechecksAfterDiscoveryWithoutRecordingAccess() {
        assertFalse(SensorPrivacyCheck.isCameraCaptureBlocked())
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        ops.passiveResult = AppOpsManager.MODE_IGNORED
        assertTrue(SensorPrivacyCheck.isCameraCaptureBlocked())
        ops.passiveResult = AppOpsManager.MODE_ERRORED
        assertTrue(SensorPrivacyCheck.isRecordingBlocked(null))
        ops.passiveResult = AppOpsManager.MODE_ALLOWED
        assertFalse(SensorPrivacyCheck.isCameraCaptureBlocked())
        assertFalse(SensorPrivacyCheck.isRecordingBlocked(null))
        assertEquals(List(3) { listOf(AppOpsManager.OPSTR_CAMERA, AppOpsManager.OPSTR_RECORD_AUDIO) }.flatten(),
            ops.checks.map { it.op })
        for (check in ops.checks) {
            assertEquals(Process.myUid(), check.uid)
            assertEquals(context.packageName, check.pkg)
            assertEquals(Build.VERSION.SDK_INT >= 36, check.modern)
            if (check.modern) assertEquals(context.attributionTag, check.tag)
        }
        assertTrue(ops.notes.isEmpty())
    }

    @Test fun deniedPermissionPolicyMuteAndAlreadyBlockedOpsNeverNote() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.denyPermissions(CAMERA, RECORD_AUDIO)
        assertEquals(SensorAccess.PERMISSION_REQUIRED, SensorPrivacyCheck.cameraAccess())
        assertEquals(SensorAccess.PERMISSION_REQUIRED, SensorPrivacyCheck.microphoneAccess())
        assertTrue(SensorPrivacyCheck.isRecordingBlocked(null))
        app.grantPermissions(CAMERA, RECORD_AUDIO)
        val admin = ComponentName(context.packageName, "Admin")
        val policy = requireNotNull(context.getSystemService(DevicePolicyManager::class.java))
        val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
        shadowOf(policy).setActiveAdmin(admin)
        try {
            audio.isMicrophoneMute = true
            policy.setCameraDisabled(admin, true)
            assertEquals(SensorAccess.POLICY, SensorPrivacyCheck.cameraAccess())
            assertEquals(SensorAccess.MUTED, SensorPrivacyCheck.microphoneAccess())
        } finally {
            audio.isMicrophoneMute = false
            policy.setCameraDisabled(admin, false)
        }
        assertTrue(ops.checks.isEmpty())
        ops.passiveResult = AppOpsManager.MODE_ERRORED
        assertEquals(SensorAccess.APP_OP_DENIED, SensorPrivacyCheck.cameraAccess())
        assertTrue(ops.notes.isEmpty())
    }

    @Test fun inconclusiveChecksDoNotReportMute() {
        ops.passiveResult = AppOpsManager.MODE_DEFAULT
        assertEquals(SensorAccess.UNKNOWN, SensorPrivacyCheck.cameraAccess())
        assertEquals(SensorAccess.UNKNOWN, SensorPrivacyCheck.microphoneAccess())
        assertTrue(ops.notes.isEmpty())
    }

    @Test
    @Config(sdk = [29, 35])
    fun foregroundOnlyAndOemFailuresAreNotInterpretedAsGlobalMute() {
        ops.raw = AppOpsManager.MODE_FOREGROUND
        ops.passiveResult = AppOpsManager.MODE_IGNORED
        assertEquals(SensorAccess.FOREGROUND_REQUIRED, SensorPrivacyCheck.cameraAccess())
        assertFalse(SensorPrivacyCheck.isMicrophoneBlocked())
        assertTrue(SensorPrivacyCheck.isRecordingBlocked(null))
        assertEquals(List(3) { Build.VERSION.SDK_INT >= 36 }, ops.taggedRawChecks)
        ops.error = SecurityException()
        assertEquals(SensorAccess.UNKNOWN, SensorPrivacyCheck.microphoneAccess())
        ops.error = IllegalStateException()
        assertEquals(SensorAccess.UNKNOWN, SensorPrivacyCheck.cameraAccess())
        assertTrue(ops.notes.isEmpty())
    }
}

@Implements(AppOpsManager::class)
@Suppress("UNUSED_PARAMETER")
class RecordingOps {
    companion object {
        fun current(): RecordingOps {
            // AndroidContext keeps its Application, while Robolectric replaces services and shadows per test.
            val app = RuntimeEnvironment.getApplication()
            val cached = requireNotNull(AndroidContext.appInstance)
            if (app !== cached) {
                for (name in listOf(Context.APP_OPS_SERVICE, Context.DEVICE_POLICY_SERVICE, Context.AUDIO_SERVICE,
                    Context.USER_SERVICE, Context.CAMERA_SERVICE)) {
                    shadowOf(cached).setSystemService(name, app.getSystemService(name))
                }
            }
            return Shadow.extract(cached.getSystemService(AppOpsManager::class.java))
        }
    }

    data class Check(val op: String, val uid: Int, val pkg: String, val modern: Boolean, val tag: String?)

    val checks = mutableListOf<Check>()
    val taggedRawChecks = mutableListOf<Boolean>()
    val notes = mutableListOf<String>()
    var passiveResult = AppOpsManager.MODE_ALLOWED
    var raw = AppOpsManager.MODE_ALLOWED
    var error: RuntimeException? = null
    var onRead: () -> Unit = {}

    @Implementation fun checkOpNoThrow(op: String, uid: Int, pkg: String) =
        check(Check(op, uid, pkg, false, null))

    @Implementation(minSdk = 36)
    fun checkOpNoThrow(op: String, uid: Int, pkg: String, tag: String?) =
        check(Check(op, uid, pkg, true, tag))

    private fun check(call: Check): Int {
        checks.add(call)
        error?.let { throw it }
        val mode = passiveResult
        onRead()
        return mode
    }

    @Implementation(minSdk = 29)
    fun unsafeCheckOpRawNoThrow(op: String, uid: Int, pkg: String) =
        raw.also { taggedRawChecks.add(false) }

    @Implementation(minSdk = 36)
    fun checkOpRawNoThrow(op: String, uid: Int, pkg: String, tag: String?) =
        raw.also { taggedRawChecks.add(true) }

    @Implementation fun noteOpNoThrow(op: String, uid: Int, pkg: String) =
        AppOpsManager.MODE_ERRORED.also { notes.add(op) }

    @Implementation(minSdk = 30)
    fun noteOpNoThrow(op: String, uid: Int, pkg: String, tag: String?, message: String?) =
        AppOpsManager.MODE_ERRORED.also { notes.add(op) }
}
