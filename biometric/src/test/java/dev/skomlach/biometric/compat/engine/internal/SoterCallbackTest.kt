package dev.skomlach.biometric.compat.engine.internal

import android.os.Looper
import androidx.core.os.CancellationSignal
import com.tencent.soter.soterserver.ISoterService
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.internal.face.soter.SoterFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.SoterFingerprintUnlockModule
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SoterCallbackTest {
    // Robolectric may reuse the cached device lockout stores across test classes.
    @Before @After fun isolateDeviceLockouts() {
        BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked { true }
    }

    private val events = mutableListOf<String>()
    private val listener = object : AuthenticationListener {
        override fun onHelp(msg: CharSequence?) { events += "help" }
        override fun onSuccess(moduleTag: Int, biometricCryptoObject: BiometricCryptoObject?) {
            events += "success"
        }
        override fun onFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "failure:$reason"
        }
        override fun onCanceled(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "cancel:$reason"
        }
    }

    private fun SoterFaceUnlockModule.callback(signal: CancellationSignal = CancellationSignal()) =
        AuthCallback(null, null, signal, ownAuthenticationRequest(listener, signal))

    private fun SoterFingerprintUnlockModule.callback(signal: CancellationSignal = CancellationSignal()) =
        AuthCallback(null, null, signal, ownAuthenticationRequest(listener, signal))

    @Test fun retiredDeviceIdDoesNotRenumberSoterServiceTransactions() {
        val stub = ISoterService.Stub::class.java
        fun transaction(name: String) =
            stub.getDeclaredField("TRANSACTION_$name").apply { isAccessible = true }.getInt(null)

        // The SDK keeps Binder transaction 11 reserved for the removed getDeviceId().
        assertEquals(10, transaction("finishSign"))
        assertEquals(12, transaction("getVersion"))
        assertEquals(13, transaction("getExtraParam"))
        assertFalse(ISoterService::class.java.methods.any { it.name == "getDeviceId" })
    }

    @Test fun missingSoterHardwareCompletesEvenWithoutPromptExtras() {
        for (module in listOf(SoterFaceUnlockModule(null), SoterFingerprintUnlockModule(null))) {
            assertFalse(module.isHardwarePresent)
            val signal = CancellationSignal()
            module.authenticate(null, signal, listener, null)
            assertTrue(signal.isCanceled)
        }
        assertEquals(listOf("failure:HARDWARE_UNAVAILABLE", "failure:HARDWARE_UNAVAILABLE"), events)
    }

    @Test fun negativeButtonPreservesExplicitUserCancellation() {
        SoterFingerprintUnlockModule(null).callback().onAuthenticationError(10310, null)
        assertEquals(listOf("cancel:CANCELED_BY_USER"), events)
    }

    @Test fun sdkCancellationTerminatesEachProviderOnce() {
        val face = CancellationSignal()
        val finger = CancellationSignal()
        listOf(SoterFaceUnlockModule(null).callback(face), SoterFingerprintUnlockModule(null).callback(finger))
            .forEach {
                it.onAuthenticationCancelled()
                it.onAuthenticationCancelled()
                it.onAuthenticationSucceeded(null)
                it.onAuthenticationFailed()
            }
        assertEquals(listOf("cancel:CANCELED", "cancel:CANCELED"), events)
        assertTrue(face.isCanceled && finger.isCanceled)
    }

    @Test fun replacedCallbacksCannotCancelOrLockTheNextRequest() {
        val module = SoterFingerprintUnlockModule(null)
        val old = module.callback()
        val current = CancellationSignal()
        val next = module.callback(current)
        old.onAuthenticationCancelled()
        old.onAuthenticationError(10309, null)
        assertFalse(current.isCanceled)
        next.onAuthenticationFailed()
        next.onAuthenticationCancelled()
        assertEquals(listOf("failure:AUTHENTICATION_FAILED", "cancel:CANCELED"), events)
    }

    private fun awaitLockoutDelivery(expected: Int = 2) {
        val deadline = System.nanoTime() + 5_000_000_000L
        val main = shadowOf(Looper.getMainLooper())
        while (events.size < expected && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
    }

    @Test fun cancellationWhileRecordingLockoutCompletesOnceAndDropsLateSdkEvents() {
        val signal = CancellationSignal()
        val callback = SoterFingerprintUnlockModule(null).callback(signal)
        callback.onAuthenticationError(10308, null)
        signal.cancel()
        callback.onAuthenticationCancelled()
        awaitLockoutDelivery(expected = 1)
        callback.onAuthenticationSucceeded(null)
        assertEquals(listOf("cancel:CANCELED"), events)
    }

    @Test fun soterTranslatesFrameworkLockoutTo10308ForBothProviders() {
        val face = SoterFaceUnlockModule(null)
        val finger = SoterFingerprintUnlockModule(null)
        face.callback().onAuthenticationError(10308, null)
        finger.callback().onAuthenticationError(10308, null)
        awaitLockoutDelivery()
        assertEquals(listOf("failure:LOCKED_OUT", "failure:LOCKED_OUT"), events)
        assertTrue(face.isLockOut && finger.isLockOut)
    }

    @Test fun onlyFingerprintMaps10309ToPermanentLockout() {
        SoterFaceUnlockModule(null).callback().onAuthenticationError(10309, null)
        SoterFingerprintUnlockModule(null).callback().onAuthenticationError(10309, null)
        awaitLockoutDelivery()
        assertEquals(listOf("failure:UNKNOWN", "failure:HARDWARE_UNAVAILABLE"), events)
        assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(BiometricType.BIOMETRIC_FACE))
        assertTrue(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(BiometricType.BIOMETRIC_FINGERPRINT))
    }

    @Test fun vendorErrorEndingInNineDoesNotPersistAFingerprintLockout() {
        SoterFingerprintUnlockModule(null).callback().onAuthenticationError(1009, null)
        assertEquals(listOf("failure:UNKNOWN"), events)
        assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(BiometricType.BIOMETRIC_FINGERPRINT))
    }
}
