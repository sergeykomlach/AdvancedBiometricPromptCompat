package dev.skomlach.biometric.compat.engine.internal

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.hardware.camera2.CameraManager
import android.hardware.fingerprint.FingerprintManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.os.CancellationSignal
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricSensorAccess
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricTrustLevel
import dev.skomlach.biometric.compat.BiometricTrustPolicy
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.MicrophoneRecording
import dev.skomlach.biometric.compat.custom.MicrophoneVoicePromptFactory
import dev.skomlach.biometric.compat.custom.SoftwareBiometricAssuranceLevel
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptDelegate
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptHost
import dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityProfile
import dev.skomlach.biometric.compat.custom.VoicePcmInput
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.BiometricModuleKey
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.ModuleFeedbackListener
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import dev.skomlach.biometric.compat.impl.resolveLegacyFingerprintUi
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.FingerprintSensorEvidence
import dev.skomlach.biometric.compat.utils.FingerprintSensorPlacement
import dev.skomlach.biometric.compat.utils.RecordingOps
import dev.skomlach.biometric.compat.utils.hardware.LegacyHardware
import dev.skomlach.biometric.compat.utils.hardware.withBiometricDiscovery
import dev.skomlach.common.contextprovider.AndroidContext
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowFingerprintManager
import org.robolectric.util.ReflectionHelpers

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ProviderAttemptTest {
    private val events = mutableListOf<String>()
    private var cancellationReason: AuthenticationFailureReason? = null
    private var cancellationDescription: CharSequence? = null
    private val listener = object : TerminalAuthenticationListener {
        override fun onHelp(msg: CharSequence?) { events += "help" }
        override fun onSuccess(moduleTag: Int, biometricCryptoObject: BiometricCryptoObject?) {
            events += "success"
        }
        override fun onFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "failure:$reason"
        }
        override fun onTerminalFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "terminal:$reason"
        }
        override fun onCanceled(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            cancellationReason = reason
            cancellationDescription = description
            events += "cancel"
        }
    }

    @Test fun fingerprintCancellationSettlesOnceWithoutAFrameworkAcknowledgment() {
        val module = API23FingerprintModule(null)
        val parent = CancellationSignal()
        val request = module.ownAuthenticationRequest(listener, parent)
        module.authenticate(null, parent, request, null)
        parent.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("cancel"), events)
        assertFalse(module.isAuthenticationCurrent(request))
    }

    @Test fun fingerprintCancellationReleasesRequestEvenIfThePlatformRetainsItsCallback() {
        val module = API23FingerprintModule(null)
        val signal = CancellationSignal()
        module.authenticate(null, signal, listener, null)
        val stale = ReflectionHelpers.getStaticField<FingerprintManager.AuthenticationCallback>(
            ShadowFingerprintManager::class.java, "pendingCallback"
        )
        signal.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ReflectionHelpers.getStaticField<Any?>(ShadowFingerprintManager::class.java, "pendingCallback"))
        assertNull(ReflectionHelpers.getField<Any?>(module, "originalCancellationSignal"))
        val target = ReflectionHelpers.getField<java.util.concurrent.atomic.AtomicReference<*>>(stale, "target")
        assertNull(target.get())
        val next = CancellationSignal()
        module.authenticate(null, next, listener, null)
        stale.onAuthenticationError(1010, "late")
        stale.onAuthenticationSucceeded(null)
        stale.onAuthenticationFailed()
        assertEquals(listOf("cancel"), events)
        assertEquals(AuthenticationFailureReason.CANCELED, cancellationReason)
        assertFalse(next.isCanceled)
        ReflectionHelpers.getStaticField<FingerprintManager.AuthenticationCallback>(
            ShadowFingerprintManager::class.java, "pendingCallback"
        ).onAuthenticationSucceeded(null)
        assertEquals(listOf("cancel", "success"), events)
        next.cancel()
    }

    @Test fun pendingFingerprintCancellationCannotSettleAReplacementRequest() {
        val module = API23FingerprintModule(null)
        val first = CancellationSignal()
        module.authenticate(null, first, listener, null)
        first.cancel()
        val second = CancellationSignal()
        module.authenticate(null, second, listener, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(events.isEmpty())
        assertFalse(second.isCanceled)
        second.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("cancel"), events)
    }

    @Test fun fingerprintAcceptsImmediateResultOnlyOnceAndDropsLateFeedback() {
        val module = API23FingerprintModule(null)
        val child = CancellationSignal()
        val callback = module.AuthCallback(null, null, child, module.ownAuthenticationRequest(listener, child))
        callback.onAuthenticationSucceeded(null)
        callback.onAuthenticationSucceeded(null)
        callback.onAuthenticationFailed()
        callback.onAuthenticationError(FingerprintManager.FINGERPRINT_ERROR_TIMEOUT, "late")
        assertEquals(listOf("success"), events)
    }

    @Test fun promptBridgeUsesSdkSensorAndUiEvidenceForThisRequest() {
        val module = API23FingerprintModule(null)
        fun bridge(
            sdk: Int,
            placement: FingerprintSensorPlacement,
            verified: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
            conflicting: Boolean = false,
            missing: Boolean = false
        ) = resolveLegacyFingerprintUi(module, missing, verifiedFrameworkOwner = verified) {
            FingerprintSensorEvidence(placement, "test", conflicting)
        }.usesFingerprintPromptBridge(sdk)

        val underDisplay = FingerprintSensorPlacement.UNDER_DISPLAY
        val side = FingerprintSensorPlacement.SIDE
        val unknown = FingerprintSensorPlacement.UNKNOWN
        assertFalse(bridge(30, underDisplay))
        assertTrue(bridge(31, underDisplay))
        assertFalse(bridge(33, side))
        assertTrue(bridge(33, side, AuthenticationUiOwner.SYSTEM))
        assertTrue(bridge(34, side))
        assertTrue(bridge(37, underDisplay))
        assertFalse(bridge(37, FingerprintSensorPlacement.OTHER))
        assertFalse(bridge(37, unknown))
        assertTrue(bridge(37, unknown, AuthenticationUiOwner.SYSTEM))
        assertFalse(bridge(37, unknown, AuthenticationUiOwner.SYSTEM, conflicting = true))
        assertFalse(bridge(37, side, AuthenticationUiOwner.COMPAT))
        assertFalse(bridge(37, underDisplay, missing = true))
        assertFalse(resolveLegacyFingerprintUi(module, false, AuthenticationUiOwner.SYSTEM) { null }
            .usesFingerprintPromptBridge(37))
    }

    @Test fun fingerprintPromptBackIsAUserCancellationAndSettlesOnce() {
        val module = API23FingerprintModule(null)
        val parent = CancellationSignal()
        var retryCalls = 0
        val retry = object : RestartPredicate {
            override fun invoke(reason: AuthenticationFailureReason?): Boolean {
                retryCalls++
                return true
            }
        }
        val request = module.ownAuthenticationRequest(listener, parent) as ModuleFeedbackListener
        request.usesFingerprintPrompt = true
        val callback = module.AuthCallback(null, retry, CancellationSignal(), request)
        callback.onAuthenticationError(1010, "unrelated vendor message")
        callback.onAuthenticationError(FingerprintManager.FINGERPRINT_ERROR_CANCELED, "late")
        callback.onAuthenticationSucceeded(null)
        assertEquals(0, retryCalls)
        assertEquals(listOf("cancel"), events)
        assertEquals(AuthenticationFailureReason.CANCELED_BY_USER, cancellationReason)
        assertNull(cancellationDescription)
        assertTrue(parent.isCanceled)
        assertFalse(module.isLockOut)
    }

    @Test fun frameworkOnlyUnwrapsTheExactErrorsOutsideTheHalRange() {
        val module = API23FingerprintModule(null)
        fun error(code: Int, prompt: Boolean = true) {
            val request = module.ownAuthenticationRequest(listener, CancellationSignal()) as ModuleFeedbackListener
            request.usesFingerprintPrompt = prompt
            module.AuthCallback(null, null, CancellationSignal(), request)
                .onAuthenticationError(code, "vendor message")
        }

        for (code in 1009..1012) error(code, prompt = false)
        val opaque = (1000..1008).toList() + listOf(8, 1013, 1015, 2009, 2010, 2011, 2012, Int.MIN_VALUE, Int.MAX_VALUE)
        for (code in opaque) error(code)
        assertEquals(List(4 + opaque.size) { "terminal:UNKNOWN" }, events)
        events.clear()
        error(1009)
        error(1011)
        error(1012)
        assertEquals(listOf("terminal:HARDWARE_UNAVAILABLE", "terminal:NO_BIOMETRICS_REGISTERED",
            "terminal:NO_HARDWARE"), events)
        assertFalse(module.isLockOut)
        assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(
            BiometricType.BIOMETRIC_FINGERPRINT))

        error(FingerprintManager.FINGERPRINT_ERROR_USER_CANCELED)
        assertEquals("cancel", events.last())
        assertEquals(AuthenticationFailureReason.CANCELED_BY_USER, cancellationReason)
        assertEquals("vendor message", cancellationDescription)
    }

    @Test @Config(sdk = [35])
    fun promptEvidenceTravelsWithTheSelectedRouteAndCannotBeSuppliedByExtras() {
        val module = API23FingerprintModule(null)
        val ui = resolveLegacyFingerprintUi(module, false) {
            FingerprintSensorEvidence(FingerprintSensorPlacement.SIDE, "test")
        }
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(
            BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FINGERPRINT), host.get()
        )
        val fromPrompt = BundleBuilder.forLegacyPrompt(builder, null, ui)
        val fromCaller = BundleBuilder.create(builder, fromPrompt)
        fun deliver(extras: Bundle) {
            Core.authenticateSelected(null, listener, selectedModules = listOf(module), softwareExtras = extras)
            ReflectionHelpers.getStaticField<FingerprintManager.AuthenticationCallback>(
                ShadowFingerprintManager::class.java, "pendingCallback"
            ).onAuthenticationError(1010, "vendor message")
        }
        try {
            deliver(fromPrompt)
            deliver(fromCaller)
            assertEquals(listOf("cancel", "terminal:UNKNOWN"), events)
        } finally {
            Core.cancelAuthentication(module)
            host.pause().stop().destroy()
        }
    }

    @Test fun fingerprintProcessingAndStorageErrorsAreTerminalWithoutLockingTheSensor() {
        val module = API23FingerprintModule(null)
        assertFalse(module.isLockOut)
        for (code in listOf(FingerprintManager.FINGERPRINT_ERROR_UNABLE_TO_PROCESS,
            FingerprintManager.FINGERPRINT_ERROR_NO_SPACE, 1007)) {
            val parent = CancellationSignal()
            val callback = module.AuthCallback(null, RestartPredicatesImpl.neverRestart(),
                CancellationSignal(), module.ownAuthenticationRequest(listener, parent))
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationError(FingerprintManager.FINGERPRINT_ERROR_LOCKOUT, "late")
            callback.onAuthenticationSucceeded(null)
            assertTrue(parent.isCanceled)
        }
        assertEquals(listOf("terminal:AUTHENTICATION_FAILED", "terminal:SENSOR_FAILED", "terminal:UNKNOWN"), events)
        assertFalse(module.isLockOut)
    }

    @Test fun timeoutCannotRestartWhenDisabledOrCompleteAgain() {
        val module = API23FingerprintModule(null)
        val parent = CancellationSignal()
        val callback = module.AuthCallback(null, RestartPredicatesImpl.neverRestart(),
            CancellationSignal(), module.ownAuthenticationRequest(listener, parent))
        callback.onAuthenticationError(FingerprintManager.FINGERPRINT_ERROR_TIMEOUT, "timeout")
        callback.onAuthenticationSucceeded(null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertTrue(parent.isCanceled)
        assertEquals(listOf("terminal:TIMEOUT"), events)
    }

    @Test fun canceledRetryCannotRestartOrDeliverTheOldResult() {
        val module = API23FingerprintModule(null)
        val parent = CancellationSignal()
        val child = CancellationSignal()
        val callback = module.AuthCallback(null, RestartPredicatesImpl.restartTimeouts(1),
            child, module.ownAuthenticationRequest(listener, parent))
        callback.onAuthenticationError(FingerprintManager.FINGERPRINT_ERROR_TIMEOUT, "timeout")
        assertTrue(child.isCanceled)
        parent.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        callback.onAuthenticationSucceeded(null)
        assertTrue(events.isEmpty())
    }

    private fun manager(
        type: BiometricType,
        profile: SoftwareBiometricSecurityProfile = SoftwareBiometricSecurityProfile.passiveCompatibility(type),
        finish: (() -> Unit) -> Unit = { it() },
        permissions: List<String> = emptyList(),
        detected: () -> Boolean = { true },
        managerPriority: Int = BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE,
        checkInput: (Bundle?) -> Unit = {}
    ) =
        object : AbstractSoftwareBiometricManager() {
            override val biometricType = type
            override val priority = managerPriority
            override val securityProfile = profile
            override val trustedCaptureForAuthentication = profile.requiresTrustedCapture
            override fun getTimeoutMessage(): CharSequence? = null
            override fun resetLockOut() = Unit
            override fun resetPermanentLockOut() = Unit
            override fun getPermissions() = permissions
            override fun isHardwareDetected() = detected()
            override fun hasEnrolledBiometric() = true
            override fun getManagers() = emptySet<Any>()
            override fun getEnrollmentSnapshot() = SoftwareBiometricEnrollment.Available(listOf("profile"))
            override fun remove(extra: Bundle?) = Unit
            override fun getEnrollBundle(name: String?) = Bundle()
            override fun getEnrolls() = listOf("profile")
            override fun authenticate(crypto: CryptoObject?, flags: Int, cancel: android.os.CancellationSignal?,
                callback: AuthenticationCallback?, handler: Handler?, extra: Bundle?) {
                events += "started"
                checkInput(extra)
                finish { callback!!.onAuthenticationSucceeded(AuthenticationResult(null)) }
            }
        }

    @Test fun initialPreparationHonorsMuteExceptForPcmAwareVoiceInput() {
        val sdk = manager(BiometricType.BIOMETRIC_VOICE, permissions = listOf(Manifest.permission.RECORD_AUDIO))
        val sensors = BiometricSensorAccess(readMicrophone = {
            dev.skomlach.biometric.compat.utils.SensorAccess.MUTED
        })
        val runtime = SoftwareBiometricRuntime(555, sdk, VoiceFactory(), 0)
        assertTrue(sensors.blocksInitialPreparation(runtime, hasVoiceInput = false))
        assertFalse(sensors.blocksInitialPreparation(runtime, hasVoiceInput = true))
        val other = SoftwareBiometricRuntime(556, sdk, null, 0)
        assertTrue(sensors.blocksInitialPreparation(other, hasVoiceInput = true))
    }

    @Test fun readerDisconnectedAfterSelectionIsNotStartedAndCanReturn() {
        val type = BiometricType.BIOMETRIC_FINGERPRINT
        var connected = true
        val sdk = manager(type, SoftwareBiometricSecurityProfile.conservativeDefault(type),
            detected = { connected })
        val module = SoftwareBiometricModule(BiometricMethod.createCustomModule(555, type),
            SoftwareBiometricRuntime(555, sdk, null, 0), null, Runnable::run, Runnable::run)
        assertTrue(module.isHardwarePresent)
        connected = false
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, Bundle())
        assertEquals(listOf("failure:HARDWARE_UNAVAILABLE"), events)
        connected = true
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, Bundle())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("failure:HARDWARE_UNAVAILABLE", "started", "success"), events)
    }

    @Test fun singleExternalReaderIsProbedOncePerStateAndCanDisconnectWithinDiscovery() {
        val type = BiometricType.BIOMETRIC_FINGERPRINT
        val key = BiometricModuleKey.software(567, type)
        var connected = true
        var reads = 0
        val sdk = manager(
            type,
            detected = {
                reads++
                connected
            },
            managerPriority = BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE
        )
        val runtime = SoftwareBiometricRuntime(key.id, sdk, null, 0)
        val modules = ReflectionHelpers.getStaticField<MutableMap<BiometricModuleKey, BiometricModule>>(
            LegacyBiometric::class.java, "moduleHashMap"
        )
        val original = modules.toMap()
        try {
            modules.clear()
            modules[key] = SoftwareBiometricModule(key.method, runtime, null, Runnable::run, Runnable::run)
            val hardware = LegacyHardware(BiometricAuthRequest.default().withType(type))
            withBiometricDiscovery {
                assertTrue(hardware.getAuthState().hardwareDetected)
                assertEquals(1, reads)
                connected = false
                assertFalse(hardware.getAuthState().hardwareDetected)
                assertEquals(2, reads)
            }
        } finally {
            modules.clear()
            modules.putAll(original)
        }
    }

    @Test fun cachedRequestsFollowSensorPolicyAndKeepIndependentFingerprint() {
        val context = AndroidContext.appContext
        val policy = requireNotNull(context.getSystemService(DevicePolicyManager::class.java))
        val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
        val admin = ComponentName(context.packageName, "Admin")
        shadowOf(policy).setActiveAdmin(admin)
        val face = BiometricType.BIOMETRIC_FACE
        val voice = BiometricType.BIOMETRIC_VOICE
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        val any = BiometricAuthRequest.default()
        fun requests(type: BiometricType) = setOf(any.withType(type), any.withType(type).withApi(BiometricApi.LEGACY_API))
        val candidates = setOf(any) + requests(face) + requests(voice) + requests(finger)
        val cache = BiometricPromptCompat::class.java.getDeclaredField("availableAuthRequests").apply { isAccessible = true }
        val originalRequests = cache.get(null)
        val initialized = BiometricPromptCompat::class.java.getDeclaredField("isBiometricInit")
            .apply { isAccessible = true }.get(null) as AtomicBoolean
        val wasInitialized = initialized.get()
        @Suppress("UNCHECKED_CAST")
        val modules = LegacyBiometric::class.java.getDeclaredField("moduleHashMap").apply { isAccessible = true }
            .get(LegacyBiometric) as MutableMap<BiometricModuleKey, BiometricModule>
        val originalModules = modules.toMap()
        var readerAvailable = true
        fun install(type: BiometricType, vararg permissions: String) {
            val key = BiometricModuleKey.software(555 + type.ordinal, type)
            val provider = manager(type, permissions = permissions.toList(), detected = { type != finger || readerAvailable })
            val runtime = SoftwareBiometricRuntime(key.id, provider, null, 0)
            modules[key] = SoftwareBiometricModule(key.method, runtime, null, Runnable::run, Runnable::run)
        }
        fun visible() = BiometricPromptCompat.getAvailableAuthRequests().toSet()
        try {
            modules.clear()
            install(face, Manifest.permission.CAMERA)
            install(voice, Manifest.permission.RECORD_AUDIO)
            install(finger)
            cache.set(null, candidates.toList())
            assertEquals(candidates, visible())
            policy.setCameraDisabled(admin, true)
            assertEquals(candidates - requests(face), visible())
            audio.isMicrophoneMute = true
            assertEquals(setOf(any) + requests(finger), visible())
            readerAvailable = false
            assertTrue(visible().isEmpty())
            policy.setCameraDisabled(admin, false)
            assertEquals(setOf(any) + requests(face), visible())
            audio.isMicrophoneMute = false
            assertEquals(candidates - requests(finger), visible())
            // Start with a cache populated while USB data was disabled.
            initialized.set(true)
            cache.set(null, (candidates - requests(finger)).toList())
            assertEquals(candidates - requests(finger), visible())
            readerAvailable = true
            assertEquals(candidates, visible())
            // An unplugged USB scanner alone must not leave an empty ANY prompt.
            modules.clear()
            cache.set(null, (setOf(any) + requests(finger)).toList())
            install(finger)
            assertEquals(setOf(any) + requests(finger), visible())
            readerAvailable = false
            assertTrue(visible().isEmpty())
            assertTrue(events.isEmpty())
        } finally {
            policy.setCameraDisabled(admin, false)
            audio.isMicrophoneMute = false
            initialized.set(wasInitialized)
            cache.set(null, originalRequests)
            modules.clear()
            modules.putAll(originalModules)
        }
    }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun explicitVoiceRechecksBeforeCaptureAndRecovers() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO)

    @Test
    @Config(shadows = [RecordingOps::class])
    fun explicitFaceRechecksBeforeCaptureAndRecovers() =
        checkSensorSelection(BiometricType.BIOMETRIC_FACE, Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA)

    @Test
    @Config(shadows = [RecordingOps::class])
    fun explicitFaceAuthenticationUsesOnlyPassiveChecks() =
        checkSensorSelection(BiometricType.BIOMETRIC_FACE, Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA) {
            prompt, callback -> prompt.authenticate(callback)
        }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun explicitVoiceSetupUsesOnlyPassiveChecks() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO) {
            prompt, callback -> prompt.setupBiometric(callback, false)
        }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun anyAuthenticationDoesNotNoteTheOnlyAvailableFaceRoute() =
        checkSensorSelection(BiometricType.BIOMETRIC_FACE, Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA,
            requestType = BiometricType.BIOMETRIC_ANY) { prompt, callback -> prompt.authenticate(callback) }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun anySetupDoesNotNoteTheOnlyAvailableVoiceRoute() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO,
            requestType = BiometricType.BIOMETRIC_ANY) { prompt, callback -> prompt.setupBiometric(callback, false) }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun suppliedPcmDoesNotRequireMicrophonePermission() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO,
            suppliedPcm = true) { prompt, callback -> prompt.authenticate(callback) }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun suppliedPcmInAnySetupIgnoresBlockedMicrophone() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO,
            requestType = BiometricType.BIOMETRIC_ANY, suppliedPcm = true) { prompt, callback -> prompt.setupBiometric(callback, false) }

    @Test
    @Config(shadows = [RecordingOps::class])
    fun anyVoiceRechecksBeforeCaptureAndRecovers() =
        checkSensorSelection(BiometricType.BIOMETRIC_VOICE, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO,
            requestType = BiometricType.BIOMETRIC_ANY)

    @Test
    @Config(shadows = [RecordingOps::class])
    fun anyFaceRechecksBeforeCaptureAndRecovers() =
        checkSensorSelection(BiometricType.BIOMETRIC_FACE, Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA,
            requestType = BiometricType.BIOMETRIC_ANY)

    private fun checkSensorSelection(
        type: BiometricType,
        permission: String,
        op: String,
        requestType: BiometricType = type,
        suppliedPcm: Boolean = false,
        allowedStart: ((BiometricPromptCompat, BiometricPromptCompat.AuthenticationCallback) -> Unit)? = null
    ) {
        val context = AndroidContext.appContext
        val ops = RecordingOps.current()
        val camera = shadowOf(context.getSystemService(CameraManager::class.java))
        val face = type == BiometricType.BIOMETRIC_FACE
        val initialized = ReflectionHelpers.getStaticField<AtomicBoolean>(BiometricPromptCompat::class.java, "isBiometricInit")
        val wasInitialized = initialized.getAndSet(true)
        val activity = Robolectric.buildActivity(FragmentActivity::class.java)
        activity.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        activity.setup()
        val request = BiometricAuthRequest.default().withType(requestType).withApi(BiometricApi.LEGACY_API)
            .withProvider(BiometricProviderType.SOFTWARE)
        val builder = BiometricPromptCompat.Builder(request, activity.get())
        if (suppliedPcm) {
            builder.setVoicePcmSample(16_000, floatArrayOf(0.25f))
            builder.setBiometricTrustPolicy(BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY))
        }
        val prompt = builder.build()
        val modules = ReflectionHelpers.getStaticField<MutableMap<BiometricModuleKey, BiometricModule>>(
            LegacyBiometric::class.java, "moduleHashMap")
        val previous = modules.toMap()
        val key = BiometricModuleKey.software(555, type)
        val profile = SoftwareBiometricSecurityProfile.passiveCompatibility(type).copy(
            requiresTrustedCapture = face, allowsCompatibilityCapture = !face)
        val sdk = manager(type, profile, permissions = listOf(permission))
        val runtime = SoftwareBiometricRuntime(key.id, sdk, if (face) null else VoiceFactory(), 0)
        val results = mutableListOf<AuthenticationResult>()
        var opened = false
        val callback = object : BiometricPromptCompat.AuthenticationCallback() {
            override fun onUIOpened() { opened = true }
            override fun onCanceled(canceled: Set<AuthenticationResult>) { results.addAll(canceled) }
            override fun onFailed(canceled: Set<AuthenticationResult>) { results.addAll(canceled) }
            override fun onSucceeded(confirmed: Set<AuthenticationResult>) { results.addAll(confirmed) }
        }
        val main = shadowOf(Looper.getMainLooper())
        fun awaitOutcome() {
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            while (!opened && results.isEmpty() && System.nanoTime() < deadline) {
                main.idleFor(Duration.ofMillis(10))
                Thread.sleep(5)
            }
        }
        try {
            if (face) camera.addCamera("front", ShadowCameraCharacteristics.newCameraCharacteristics())
            modules.clear()
            modules[key] = SoftwareBiometricModule(key.method, runtime, null, Runnable::run, Runnable::run)
            ReflectionHelpers.setField(builder, "isTruncateChecked", true)
            val app = shadowOf(requireNotNull(AndroidContext.appInstance))
            if (suppliedPcm && requestType == type) app.denyPermissions(permission) else app.grantPermissions(permission)
            if (allowedStart != null) {
                if (suppliedPcm) ops.passiveResult = AppOpsManager.MODE_IGNORED
                allowedStart(prompt, callback)
                awaitOutcome()
                assertTrue("Unexpected AppOps notes: ${ops.notes}", ops.notes.isEmpty())
                assertTrue("Expected selected launch, got $results", opened || events.contains("started"))
                if (suppliedPcm) {
                    assertTrue(ops.checks.none { it.op == op })
                    assertFalse(permission in builder.getSelectedTypePermissions(type))
                    builder.clearVoiceSample()
                    assertTrue(permission in builder.getSelectedTypePermissions(type))
                } else assertTrue(ops.checks.count { it.op == op } >= 2)
                return
            }
            // Access changes after the first successful read, in the same request.
            ops.onRead = { if (ops.checks.last().op == op) ops.passiveResult = AppOpsManager.MODE_IGNORED }
            val blockedMessage = if (face) {
                R.string.biometriccompat_sensor_privacy_start_use_camera_notification_content_title
            } else {
                R.string.biometriccompat_sensor_privacy_start_use_mic_notification_content_title
            }
            for (setup in listOf(false, true)) {
                results.clear()
                ops.checks.clear()
                ops.passiveResult = AppOpsManager.MODE_ALLOWED
                if (setup) prompt.setupBiometric(callback, false)
                else prompt.authenticate(callback)
                awaitOutcome()
                assertTrue("setup=$setup, checks=${ops.checks}", ops.checks.count { it.op == op } >= 2)
                assertTrue(ops.notes.isEmpty())
                assertEquals(type, results.single().type)
                assertEquals(AuthenticationFailureReason.HARDWARE_UNAVAILABLE, results.single().reason)
                assertEquals(context.getString(blockedMessage), results.single().description)
                assertTrue(events.isEmpty())
            }
            // The same prompt can be retried after access is restored.
            results.clear()
            ops.checks.clear()
            ops.onRead = {}
            ops.passiveResult = AppOpsManager.MODE_ALLOWED
            prompt.authenticate(callback)
            awaitOutcome()
            assertTrue("Expected normal launch, got $results", opened || events.contains("started"))
            assertTrue(ops.checks.count { it.op == op } >= 2)
            assertTrue(ops.notes.isEmpty())
        } finally {
            prompt.cancelAuthentication()
            main.idle()
            if (face) camera.removeCamera("front")
            modules.clear()
            modules.putAll(previous)
            initialized.set(wasInitialized)
            builder.release()
            activity.pause().stop().destroy()
        }
    }

    @Test fun invalidProviderEnrollmentFlagTerminatesBeforeStartAndAllowsImmediateRetry() {
        val face = BiometricType.BIOMETRIC_FACE
        val manager = manager(face, SoftwareBiometricSecurityProfile.conservativeDefault(face))
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_FACE,
            SoftwareBiometricRuntime(555, manager, null, 0), null, Runnable::run, Runnable::run)
        val wrong = Bundle().apply { putBoolean("is_enrollment", true) }
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, wrong)
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, Bundle())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertNull(module.bundle)
        assertEquals(listOf("terminal:INSUFFICIENT_TRUST", "started", "success"), events)
    }

    @Test fun controlledSoftwareFactorsCanAuthorizeButBehaviorRemainsSupplemental() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val behavior = BiometricType.BIOMETRIC_BEHAVIOR
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        try {
            for (type in listOf(BiometricType.BIOMETRIC_FACE, fingerprint, BiometricType.BIOMETRIC_PALMPRINT,
                BiometricType.BIOMETRIC_HEARTRATE, behavior)) {
                val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default().withType(type), activity.get())
                try {
                    val profile = SoftwareBiometricSecurityProfile.passiveCompatibility(type)
                    val sdk = manager(type, if (type == behavior) profile else profile.copy(
                        assurance = if (type == fingerprint) SoftwareBiometricAssuranceLevel.VENDOR_BACKED else profile.assurance,
                        requiresTrustedCapture = true, allowsCompatibilityCapture = false))
                    val module = SoftwareBiometricModule(BiometricMethod.createCustomModule(555, type),
                        SoftwareBiometricRuntime(555, sdk, null, 0), null, Runnable::run, Runnable::run)
                    builder.publishDeferredRoutes(mapOf(type to SelectedBiometricRoute(type, BiometricProviderType.SOFTWARE,
                        usesBiometricPromptHardware = false, permissions = emptyList(), module = module)), emptySet())
                    if (type == behavior) {
                        assertFalse(type in builder.getEligibleAuthenticationTypes())
                        builder.setBiometricTrustPolicy(BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY,
                            allowBehaviorOnlySuccess = true))
                        assertFalse(type in builder.getEligibleAuthenticationTypes())
                        events.clear()
                        module.authenticateWithExtras(null, CancellationSignal(), listener, null, BundleBuilder.create(builder))
                        shadowOf(Looper.getMainLooper()).idle()
                        assertEquals(listOf("terminal:INSUFFICIENT_TRUST"), events)
                        continue
                    }
                    assertTrue(type.name, type in builder.getEligibleAuthenticationTypes())
                    events.clear()
                    module.authenticateWithExtras(null, CancellationSignal(), listener, null, BundleBuilder.create(builder))
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(type.name, listOf("started", "success"), events)
                } finally {
                    builder.release()
                }
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private class VoiceFactory : MicrophoneVoicePromptFactory {
        override val biometricType = BiometricType.BIOMETRIC_VOICE
        override val requiresReadyExtrasBeforeAuthentication = true
        lateinit var microphone: MicrophoneVoicePromptFactory.Callbacks
        override fun create(host: SoftwareBiometricPromptHost): SoftwareBiometricPromptDelegate {
            microphone = host.callbacks as MicrophoneVoicePromptFactory.Callbacks
            return object : SoftwareBiometricPromptDelegate {}
        }
    }

    @Test fun delayedVoiceMatchCannotOutliveThePromptOrTheSelectedProvider() {
        val voice = BiometricType.BIOMETRIC_VOICE
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default().withType(voice), activity.get())
        try {
            for (cancelPrompt in listOf(true, false)) {
                lateinit var finish: () -> Unit
                val runtime = SoftwareBiometricRuntime(555, manager(voice, finish = { finish = it }), VoiceFactory(), 0)
                val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_VOICE, runtime, null, Runnable::run, Runnable::run)
                val recording = MicrophoneRecording(runtime)
                val input = recording.prepare(VoicePcmInput.replace(null, 16_000, listOf(floatArrayOf(0.25f))))
                events.clear()
                module.authenticateWithExtras(null, CancellationSignal(), listener, null, BundleBuilder.create(builder, input))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf("started"), events)
                if (cancelPrompt) recording.close() else runtime.selectionIsActive = { false }
                finish()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf("started", "terminal:INSUFFICIENT_TRUST"), events)
            }
        } finally {
            builder.release()
            activity.pause().stop().destroy()
        }
    }

    @Test fun defaultVoiceUsesOneRecordingFromItsOwnPromptAndRejectsInjectedOrReplayedPcm() {
        val voice = BiometricType.BIOMETRIC_VOICE
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default().withType(voice), activity.get())
        val received = mutableListOf<Float>()
        val sdk = manager(voice) { received += VoicePcmInput.read(requireNotNull(it)).single().single() }
        val factory = VoiceFactory()
        val runtime = SoftwareBiometricRuntime(555, sdk, factory, 0)
        fun module(owner: SoftwareBiometricRuntime) = SoftwareBiometricModule(
            BiometricMethod.CUSTOM_VOICE, owner, null, Runnable::run, Runnable::run)
        val selected = module(runtime)
        var prepared: Bundle? = null
        val host = SoftwareBiometricPromptHost(activity.get(), builder, false, null,
            object : SoftwareBiometricPromptHost.Callbacks {
                override fun isPromptActive() = true
                override fun onHelp(message: CharSequence) = Unit
                override fun onFailure(result: AuthenticationResult) = fail(result.toString())
                override fun onReady(extras: Bundle?) { prepared = extras }
            })
        fun attempt(input: Bundle?, expected: List<String>, target: SoftwareBiometricModule = selected) {
            events.clear()
            target.authenticateWithExtras(null, CancellationSignal(), listener, null, BundleBuilder.create(builder, input))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(expected, events)
        }
        val rejected = listOf("terminal:INSUFFICIENT_TRUST")
        val success = listOf("started", "success")
        val prompt = checkNotNull(runtime.createPrompt(host))
        try {
            builder.publishDeferredRoutes(mapOf(voice to SelectedBiometricRoute(voice, BiometricProviderType.SOFTWARE,
                usesBiometricPromptHardware = false, permissions = emptyList(), module = selected)), emptySet())
            assertTrue(voice in builder.getEligibleAuthenticationTypes())
            val raw = VoicePcmInput.replace(null, 16_000, listOf(floatArrayOf(0.25f)))
            factory.microphone.onReady(raw)
            attempt(prepared, rejected)
            factory.microphone.onMicrophoneReady(raw)
            val recorded = requireNotNull(prepared)
            assertFalse(VoicePcmInput.hasInput(recorded))
            raw.getFloatArray("voice.pcm_float")!![0] = 0.5f
            attempt(recorded, rejected, module(SoftwareBiometricRuntime(556, sdk, factory, 0)))
            attempt(Bundle(recorded).apply { putAll(raw) }, rejected)
            builder.setExtras(recorded)
            attempt(null, rejected)
            builder.setExtras(null)
            attempt(recorded, success)
            attempt(recorded, rejected)
            assertEquals(listOf(0.25f), received)

            val canceled = checkNotNull(runtime.createPrompt(host))
            factory.microphone.onMicrophoneReady(raw)
            canceled.cancel()
            attempt(prepared, rejected)
            canceled.dispose()
            builder.setExtras(raw)
            assertFalse(voice in builder.getEligibleAuthenticationTypes())
            attempt(raw, rejected)
            builder.setBiometricTrustPolicy(BiometricTrustPolicy(BiometricTrustLevel.COMPATIBILITY))
            assertTrue(voice in builder.getEligibleAuthenticationTypes())
            attempt(raw, success)
            assertEquals(listOf(0.25f, 0.5f), received)
            builder.clearVoiceSample()
            builder.setBiometricTrustPolicy(BiometricTrustPolicy(BiometricTrustLevel.SYSTEM_BIOMETRIC))
            assertFalse(voice in builder.getEligibleAuthenticationTypes())
            builder.setBiometricTrustPolicy(BiometricTrustPolicy())
            builder.enableSilentAuth()
            assertFalse(voice in builder.getEligibleAuthenticationTypes())
        } finally {
            prompt.dispose()
            builder.release()
            activity.pause().stop().destroy()
        }
    }
}
