package dev.skomlach.biometric.compat.engine.internal.face

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.os.CancellationSignal as CancellationSignalCompat
import com.hihonor.android.facerecognition.FaceManager as HonorFaceManager
import com.huawei.facerecognition.FaceManager
import com.huawei.facerecognition.HuaweiFaceContext
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricSensorAccess
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.face.huawei.Huawei3DFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.Hihonor3DFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiLocalAuthentication
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.loadOptionalHuaweiSdk
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.common.contextprovider.AndroidContext
import java.security.Signature
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSystemProperties
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HuaweiLocalAuthenticationTest {
    @Test
    fun onlyLocalAuthenticationOnEmuiTenZeroNeedsTheAppCamera() {
        ShadowBuild.setManufacturer("HUAWEI")
        val face = "com.huawei.permission.USE_FACERECOGNITION"
        for (version in listOf("EmotionUI_10.0.0", "EMUI_10.0", "EmotionUI_10.0.0.180")) {
            ShadowSystemProperties.override("ro.build.version.emui", version)
            assertEquals(version, listOf(face, Manifest.permission.CAMERA),
                BiometricManagerCompat.getHardwarePermissions(BiometricMethod.FACE_HUAWEI3D))
        }
        for (method in listOf(BiometricMethod.FACE_HUAWEI, BiometricMethod.FACE_HIHONOR3D,
            BiometricMethod.FACE_ANDROIDAPI, BiometricMethod.FINGERPRINT_API23)) {
            assertFalse(Manifest.permission.CAMERA in BiometricManagerCompat.getHardwarePermissions(method))
        }
        for (version in listOf("EmotionUI_10.1.0", "EmotionUI_11.0.0", "EmotionUI_10.01", "MagicUI_10.0", "")) {
            ShadowSystemProperties.override("ro.build.version.emui", version)
            assertEquals(version, listOf(face),
                BiometricManagerCompat.getHardwarePermissions(BiometricMethod.FACE_HUAWEI3D))
        }
    }

    @Test
    fun firmwareFallbackRequiresAHuaweiBuildAndDefersToTheEmuiProperty() {
        val display = Build.DISPLAY
        try {
            ReflectionHelpers.setStaticField(Build::class.java, "DISPLAY", "LYA-L29 10.0.0.180(C432E7R1P5)")
            val context = RuntimeEnvironment.getApplication()
            ShadowBuild.setManufacturer("Other")
            assertFalse(HuaweiLocalAuthentication.requiresCamera(context))
            ShadowBuild.setManufacturer("Huawei")
            assertTrue(HuaweiLocalAuthentication.requiresCamera(context))
            ShadowSystemProperties.override("ro.build.version.emui", "EmotionUI_10.1.0")
            assertFalse(HuaweiLocalAuthentication.requiresCamera(context))
        } finally {
            ReflectionHelpers.setStaticField(Build::class.java, "DISPLAY", display)
        }
    }

    private class RecordingFaceManager : FaceManager() {
        val callbacks = mutableListOf<AuthenticationCallback>()
        var denyStart = false

        override fun isHardwareDetected() = true
        override fun hasEnrolledTemplates() = true
        override fun authenticate(crypto: CryptoObject?, cancel: CancellationSignal, flags: Int,
                                  callback: AuthenticationCallback, handler: Handler) {
            callbacks += callback
            if (denyStart) throw SecurityException("Firmware denied access")
        }
    }

    private class FailureRecorder : AuthenticationListener {
        val failures = mutableListOf<AuthenticationFailureReason?>()
        override fun onFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            failures += reason
        }
        val cancellations = mutableListOf<AuthenticationFailureReason?>()
        override fun onCanceled(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            cancellations += reason
        }
        override fun onHelp(msg: CharSequence?) = Unit
        override fun onSuccess(moduleTag: Int, biometricCryptoObject: BiometricCryptoObject?) = error("Unexpected success")
    }

    private fun withEmuiTenCamera(
        check: (Huawei3DFaceUnlockModule, RecordingFaceManager, FailureRecorder) -> Unit
    ) {
        ShadowBuild.setManufacturer("HUAWEI")
        ShadowSystemProperties.override("ro.build.version.emui", "EmotionUI_10.0.0")
        val app = requireNotNull(AndroidContext.appInstance)
        val granted = app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val manager = RecordingFaceManager()
        val module = Huawei3DFaceUnlockModule(null)
        ReflectionHelpers.setField(module, "huawei3DFaceManager",
            requireNotNull(HuaweiLocalAuthentication.load(HuaweiFaceContext(app, manager))))
        try {
            check(module, manager, FailureRecorder())
        } finally {
            if (granted) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            else shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        }
    }

    @Test
    fun selectedHuaweiSdkRouteRechecksTheGrantBeforeEveryAttempt() = withEmuiTenCamera { module, manager, listener ->
        val app = shadowOf(requireNotNull(AndroidContext.appInstance))
        val route = SelectedBiometricRoute(BiometricType.BIOMETRIC_FACE, BiometricProviderType.HARDWARE,
            false, BiometricManagerCompat.getUsedPermissions(module), module = module)
        val blocked = BiometricSensorAccess(readCamera = { SensorAccess.POLICY })
        assertTrue(blocked.blocks(module))
        assertEquals(Manifest.permission.CAMERA, blocked.blockedPermission(route))
        assertNull(blocked.blockedPermission(route.copy(usesBiometricPromptHardware = true)))

        fun attempt(signal: CancellationSignalCompat = CancellationSignalCompat()) =
            module.authenticate(null, signal, listener, null)
        manager.denyStart = true
        app.denyPermissions(Manifest.permission.CAMERA)
        attempt(CancellationSignalCompat().apply { cancel() })
        assertTrue(listener.failures.isEmpty())
        attempt()
        assertTrue(manager.callbacks.isEmpty())
        app.grantPermissions(Manifest.permission.CAMERA)
        attempt()
        assertEquals(1, manager.callbacks.size)
        app.denyPermissions(Manifest.permission.CAMERA)
        attempt()
        assertEquals(1, manager.callbacks.size)
        assertEquals(List(3) { AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR }, listener.failures)
    }

    @Test
    fun delayedHuaweiRetryHonorsRevocationAndCancellation() = withEmuiTenCamera { module, manager, listener ->
        val app = shadowOf(requireNotNull(AndroidContext.appInstance))
        val retry = object : RestartPredicate {
            override fun invoke(reason: AuthenticationFailureReason?) = reason == AuthenticationFailureReason.TIMEOUT
        }
        val main = shadowOf(Looper.getMainLooper())
        for (cancel in listOf(false, true)) {
            listener.failures.clear()
            manager.callbacks.clear()
            app.grantPermissions(Manifest.permission.CAMERA)
            val signal = CancellationSignalCompat()
            module.authenticate(null, signal, listener, retry)
            manager.callbacks.single().onAuthenticationError(
                FaceManager.FACE_ERROR_TIMEOUT, "Timeout")
            assertTrue(listener.failures.isEmpty())
            app.denyPermissions(Manifest.permission.CAMERA)
            if (cancel) signal.cancel()
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(1, manager.callbacks.size)
            if (cancel) {
                assertTrue(listener.failures.isEmpty())
                assertEquals(listOf(AuthenticationFailureReason.CANCELED), listener.cancellations)
            } else assertEquals(listOf(AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR), listener.failures)
        }
    }

    @Test
    fun localAuthenticationUsesFaceManagerCodesInsteadOfLegacyRequestCodes() = withEmuiTenCamera { module, manager, listener ->
        shadowOf(requireNotNull(AndroidContext.appInstance)).grantPermissions(Manifest.permission.CAMERA)
        val errors = mapOf(
            FaceManager.FACE_ERROR_HW_UNAVAILABLE to AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
            FaceManager.FACE_ERROR_UNABLE_TO_PROCESS to AuthenticationFailureReason.AUTHENTICATION_FAILED,
            FaceManager.FACE_ERROR_TIMEOUT to AuthenticationFailureReason.TIMEOUT,
            FaceManager.FACE_ERROR_NO_SPACE to AuthenticationFailureReason.SENSOR_FAILED,
            FaceManager.FACE_ERROR_NOT_ENROLLED to AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED,
            FaceManager.FACE_ERROR_HW_NOT_PRESENT to AuthenticationFailureReason.NO_HARDWARE,
            FaceManager.FACE_ERROR_VENDOR_BASE + 3 to AuthenticationFailureReason.UNKNOWN
        )
        for (code in errors.keys) {
            module.authenticate(null, CancellationSignalCompat(), listener, null)
            val callback = manager.callbacks.last()
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationFailed()
        }
        assertEquals(errors.values.toList(), listener.failures)
        assertFalse(module.isLockOut)
    }

    @Test
    fun sdkCancellationIsTerminalAndKeepsItsSource() = withEmuiTenCamera { module, manager, listener ->
        shadowOf(requireNotNull(AndroidContext.appInstance)).grantPermissions(Manifest.permission.CAMERA)
        for (code in listOf(FaceManager.FACE_ERROR_CANCELED, FaceManager.FACE_ERROR_USER_CANCELED)) {
            val signal = CancellationSignalCompat()
            module.authenticate(null, signal, listener, null)
            val callback = manager.callbacks.last()
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationSucceeded(null)
            assertTrue(signal.isCanceled)
        }
        assertTrue(listener.failures.isEmpty())
        assertEquals(listOf(AuthenticationFailureReason.CANCELED, AuthenticationFailureReason.CANCELED_BY_USER),
            listener.cancellations)
    }

    @Test
    fun honorUsesTheFaceManagerContractForTimeoutAndUserCancel() {
        val manager = object : HonorFaceManager() {
            override val isHardwareDetected = true
            override fun hasEnrolledTemplates() = true
            lateinit var last: AuthenticationCallback
            override fun authenticate(var1: CryptoObject?, var2: CancellationSignal?, var3: Int,
                                      var4: AuthenticationCallback?, var5: Handler?) {
                last = requireNotNull(var4)
            }
        }
        val module = Hihonor3DFaceUnlockModule(null)
        ReflectionHelpers.setField(module, "hihonor3DFaceManager", manager)
        val listener = FailureRecorder()
        module.authenticate(null, CancellationSignalCompat(), listener, null)
        manager.last.onAuthenticationError(HonorFaceManager.FACE_ERROR_TIMEOUT, null)
        module.authenticate(null, CancellationSignalCompat(), listener, null)
        manager.last.onAuthenticationError(HonorFaceManager.FACE_ERROR_USER_CANCELED, null)
        assertEquals(listOf(AuthenticationFailureReason.TIMEOUT), listener.failures)
        assertEquals(listOf(AuthenticationFailureReason.CANCELED_BY_USER), listener.cancellations)
    }

    @Test
    fun bundledSdkDoesNotEnableTheRouteWithoutAFirmwareManager() {
        assertNull(HuaweiLocalAuthentication.load(RuntimeEnvironment.getApplication()))
    }

    @Test
    fun vendorLinkageAndPermissionFailuresDoNotExposeAnAdapter() {
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoClassDefFoundError("Missing Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw NoSuchMethodError("Incompatible Huawei SDK") })
        assertNull(loadOptionalHuaweiSdk<Any> { throw SecurityException("Not authorized by Huawei") })
    }

    @Test
    fun bundledSdkConnectsToFirmwareAndPreservesTheAuthenticationOperation() {
        val manager = object : FaceManager() {
            override fun isHardwareDetected() = true
            override fun hasEnrolledTemplates() = true
            override fun authenticate(crypto: CryptoObject?, cancel: CancellationSignal, flags: Int,
                                      callback: AuthenticationCallback, handler: Handler) {
                callback.onAuthenticationSucceeded(AuthenticationResult(crypto))
            }
        }
        val context = HuaweiFaceContext(RuntimeEnvironment.getApplication(), manager)
        val adapter = requireNotNull(HuaweiLocalAuthentication.load(context))
        assertSame(manager, adapter.manager)
        assertTrue(adapter.isHardwareDetected)
        assertTrue(adapter.hasEnrolledTemplates())

        val signature = Signature.getInstance("SHA256withRSA")
        var returned: Signature? = null
        adapter.authenticate(BiometricCryptoObject(signature = signature), CancellationSignal(),
            object : HuaweiLocalAuthentication.Callback {
                override fun onAuthenticationError(code: Int, message: CharSequence?) = error("Error $code")
                override fun onAuthenticationHelp(code: Int, message: CharSequence?) = Unit
                override fun onAuthenticationFailed() = error("Unexpected failure")
                override fun onAuthenticationSucceeded(crypto: BiometricCryptoObject) {
                    returned = crypto.signature
                }
            }, Handler(Looper.getMainLooper()))
        assertSame(signature, returned)
    }
}
