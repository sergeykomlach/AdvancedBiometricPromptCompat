package dev.skomlach.biometric.compat.engine.internal

import android.hardware.fingerprint.FingerprintManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.os.CancellationSignal
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricTrustLevel
import dev.skomlach.biometric.compat.BiometricTrustPolicy
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BundleBuilder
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
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ProviderAttemptTest {
    private val events = mutableListOf<String>()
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
            events += "cancel"
        }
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
        checkInput: (Bundle?) -> Unit = {}
    ) =
        object : AbstractSoftwareBiometricManager() {
            override val biometricType = type
            override val securityProfile = profile
            override val trustedCaptureForAuthentication = profile.requiresTrustedCapture
            override fun getTimeoutMessage(): CharSequence? = null
            override fun resetLockOut() = Unit
            override fun resetPermanentLockOut() = Unit
            override fun getPermissions() = emptyList<String>()
            override fun isHardwareDetected() = true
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

    @Test fun controlledSoftwareFactorsCanAuthorizeByDefaultAndBehaviorRequiresExplicitOptIn() {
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
