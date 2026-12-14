package dev.skomlach.biometric.compat.engine.internal

import android.hardware.fingerprint.FingerprintManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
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

    @Test fun invalidProviderEnrollmentFlagTerminatesBeforeStartAndAllowsImmediateRetry() {
        val manager = object : AbstractSoftwareBiometricManager() {
            override val biometricType = BiometricType.BIOMETRIC_FACE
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
                callback!!.onAuthenticationSucceeded(AuthenticationResult(null))
            }
        }
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_FACE,
            SoftwareBiometricRuntime(555, manager, null, 0), null, Runnable::run, Runnable::run)
        val wrong = Bundle().apply { putBoolean("is_enrollment", true) }
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, wrong)
        module.authenticateWithExtras(null, CancellationSignal(), listener, null, Bundle())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertNull(module.bundle)
        assertEquals(listOf("terminal:INSUFFICIENT_TRUST", "started", "success"), events)
    }
}
