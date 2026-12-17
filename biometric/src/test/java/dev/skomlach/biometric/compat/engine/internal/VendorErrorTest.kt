package dev.skomlach.biometric.compat.engine.internal

import android.os.Looper
import androidx.core.os.CancellationSignal
import com.hihonor.android.facerecognition.FaceRecognizeManager.FaceRecognizeCallback as HonorEvents
import com.huawei.facerecognition.FaceRecognizeManager.FaceRecognizeCallback as HuaweiEvents
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSessionGuard
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.internal.face.android.AndroidFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.facelock.FacelockOldModule
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.HihonorFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.impl.HihonorFaceManager
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.impl.HihonorFaceRecognizeManager
import dev.skomlach.biometric.compat.engine.internal.face.huawei.HuaweiFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiFaceManager
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiFaceRecognizeManager
import dev.skomlach.biometric.compat.engine.internal.face.lava.FaceunlockLavaModule
import dev.skomlach.biometric.compat.engine.internal.face.miui.MiuiFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.oppo.OppoFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.samsung.SamsungFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.iris.android.AndroidIrisUnlockModule
import dev.skomlach.biometric.compat.engine.internal.iris.samsung.SamsungIrisUnlockModule
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class VendorErrorTest {
    private val events = mutableListOf<String>()
    private val main = shadowOf(Looper.getMainLooper())
    private val listener = object : TerminalAuthenticationListener {
        override fun onHelp(msg: CharSequence?) { events += "help" }
        override fun onSuccess(moduleTag: Int, biometricCryptoObject: BiometricCryptoObject?) { events += "success" }
        override fun onFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "feedback:$reason"
        }
        override fun onTerminalFailure(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "terminal:$reason"
        }
        override fun onCanceled(moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?) {
            events += "cancel:$reason"
        }
    }

    @Before @After fun resetLockouts() {
        BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked { true }
    }

    private fun expect(code: Int, event: String, deliver: (CancellationSignal) -> Unit) {
        events.clear()
        val parent = CancellationSignal()
        deliver(parent)
        main.idleFor(Duration.ofSeconds(3))
        assertEquals("code $code", listOf(event), events)
        assertTrue("request $code released", parent.isCanceled)
        for (type in listOf(BiometricType.BIOMETRIC_FACE, BiometricType.BIOMETRIC_IRIS)) {
            assertFalse(BiometricLockoutFix.isLockOut(type))
            assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(type))
        }
    }

    @Test fun samsungFacePreservesCameraAndDatabaseErrors() {
        val face = SamsungFaceUnlockModule(null)
        for ((code, event) in mapOf(
            10005 to "terminal:HARDWARE_UNAVAILABLE", 10003 to "terminal:HARDWARE_UNAVAILABLE",
            1004 to "terminal:HARDWARE_UNAVAILABLE", 1006 to "terminal:AUTHENTICATION_FAILED",
            5 to "cancel:CANCELED", 1007 to "terminal:UNKNOWN", 1009 to "terminal:UNKNOWN"
        )) expect(code, event) { parent ->
            val callback = face.AuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, parent))
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationError(5, null)
            callback.onAuthenticationSucceeded(null)
        }
    }

    @Test fun samsungIrisOnlyIgnoresExactPreviewHints() {
        val iris = SamsungIrisUnlockModule(null)
        for ((code, event) in mapOf(
            1004 to "terminal:HARDWARE_UNAVAILABLE", 1001 to "terminal:HARDWARE_UNAVAILABLE",
            1002 to "terminal:HARDWARE_UNAVAILABLE", 1003 to "terminal:HARDWARE_UNAVAILABLE",
            5000 to "terminal:TIMEOUT", 1005 to "terminal:TIMEOUT", 4 to "cancel:CANCELED",
            1007 to "terminal:UNKNOWN", 1010 to "terminal:UNKNOWN", 1011 to "terminal:UNKNOWN"
        )) expect(code, event) { parent ->
            val callback = iris.AuthCallback(null, null, CancellationSignal(), iris.ownAuthenticationRequest(listener, parent))
            for (hint in listOf(7, 10, 11)) callback.onAuthenticationError(hint, null)
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationFailed()
        }
    }

    @Test fun miuiDistinguishesBinderErrorsTimeoutsAndCancellation() {
        val face = MiuiFaceUnlockModule(null)
        for ((code, event) in mapOf(
            2100 to "terminal:HARDWARE_UNAVAILABLE", 2001 to "terminal:HARDWARE_UNAVAILABLE",
            2002 to "terminal:HARDWARE_UNAVAILABLE", 2003 to "terminal:TIMEOUT",
            34 to "cancel:CANCELED", 2000 to "cancel:CANCELED", 5 to "cancel:CANCELED",
            10 to "cancel:CANCELED_BY_USER", 1034 to "terminal:UNKNOWN", 2009 to "terminal:UNKNOWN"
        )) expect(code, event) { parent ->
            face.AuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, parent))
                .onAuthenticationError(code, null)
        }
    }

    @Test fun androidFaceOnlyMapsItsExactNoFaceCode() {
        val face = AndroidFaceUnlockModule(null)
        for (code in listOf(1006, 1007, 1009, 1010, 1013, 2009)) {
            expect(code, if (code == 1006) "terminal:AUTHENTICATION_FAILED" else "terminal:UNKNOWN") { parent ->
                face.FaceManagerAuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, parent))
                    .onAuthenticationError(code, null)
            }
        }
    }

    @Test fun androidIrisAndOppoDoNotTruncateVendorCodes() {
        val iris = AndroidIrisUnlockModule(null)
        val face = OppoFaceUnlockModule(null)
        for (code in listOf(1005, 1007, 1009, 1010, 1013, 2009)) {
            expect(code, "terminal:UNKNOWN") { parent ->
                iris.AuthCallback(null, null, CancellationSignal(), iris.ownAuthenticationRequest(listener, parent))
                    .onAuthenticationError(code, null)
            }
            expect(code, "terminal:UNKNOWN") { parent ->
                face.AuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, parent))
                    .onAuthenticationError(code, null)
            }
        }
    }

    @Test fun canceledAttemptCannotWriteLateLockout() {
        val face = MiuiFaceUnlockModule(null)
        for (code in listOf(7, 9)) expect(code, "cancel:CANCELED") { parent ->
            val callback = face.AuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, parent))
            parent.cancel()
            callback.onAuthenticationError(code, null)
            callback.onAuthenticationSucceeded(null)
        }
    }

    @Test fun faceLockCancellationIsTerminal() {
        val face = FacelockOldModule(null)
        for ((code, event) in mapOf(
            5 to "cancel:CANCELED", 8 to "terminal:TIMEOUT", 1 to "terminal:HARDWARE_UNAVAILABLE",
            7 to "terminal:AUTHENTICATION_FAILED", 1005 to "terminal:UNKNOWN"
        )) expect(code, event) { parent ->
            face.ProxyListener(null, null, parent, face.ownAuthenticationRequest(listener, parent))
                .onAuthenticationError(code, null)
        }
    }

    @Test fun samsungLockoutCodesAreSpecificToTheManager() {
        val face = SamsungFaceUnlockModule(null)
        val iris = SamsungIrisUnlockModule(null)
        val first = CancellationSignal()
        val second = CancellationSignal()
        face.AuthCallback(null, null, CancellationSignal(), face.ownAuthenticationRequest(listener, first))
            .onAuthenticationError(10001, null)
        iris.AuthCallback(null, null, CancellationSignal(), iris.ownAuthenticationRequest(listener, second))
            .onAuthenticationError(6, null)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (events.size < 2 && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertEquals(listOf("terminal:LOCKED_OUT", "terminal:LOCKED_OUT"), events)
        assertTrue(face.isLockOut && iris.isLockOut)
        assertTrue(first.isCanceled && second.isCanceled)
    }

    @Test fun samsungIrisRetryKeepsTheRequestAndIgnoresTheOldCallback() {
        val iris = SamsungIrisUnlockModule(null)
        val parent = CancellationSignal()
        val child = CancellationSignal()
        val callback = iris.AuthCallback(null, RestartPredicatesImpl.restartTimeouts(1), child,
            iris.ownAuthenticationRequest(listener, parent))
        callback.onAuthenticationError(5000, null)
        callback.onAuthenticationError(6, null)
        callback.onAuthenticationSucceeded(null)
        assertTrue(child.isCanceled)
        assertFalse(parent.isCanceled)
        assertTrue(events.isEmpty())
        iris.ownAuthenticationRequest(listener, CancellationSignal())
        main.idleFor(Duration.ofSeconds(3))
        assertTrue(events.isEmpty())
        assertFalse(iris.isLockOut)
    }

    @Test fun boundServicesReleaseTheOwnedAttemptEvenWithoutACallerSignal() {
        val old = FacelockOldModule(null)
        val lava = FaceunlockLavaModule(null)
        // Keep the SDK offline and deliver the final callbacks through the actual registered proxies.
        ReflectionHelpers.setField(old, "faceLockHelper", null)
        ReflectionHelpers.setField(lava, "faceLockHelper", null)
        old.authenticate(null, null, listener, RestartPredicatesImpl.neverRestart())
        lava.authenticate(null, null, listener, RestartPredicatesImpl.neverRestart())
        val first = ReflectionHelpers.getField<FacelockOldModule.ProxyListener>(old, "facelockProxyListener")
        val second = ReflectionHelpers.getField<FaceunlockLavaModule.ProxyListener>(lava, "facelockProxyListener")
        first.onAuthenticationError(7, null)
        second.onAuthenticationError()
        assertEquals(listOf("terminal:AUTHENTICATION_FAILED", "terminal:UNKNOWN"), events)
        assertNull(ReflectionHelpers.getField<Any?>(old, "facelockProxyListener"))
        assertNull(ReflectionHelpers.getField<Any?>(lava, "facelockProxyListener"))
        assertFalse(old.isLockOut)
    }

    @Test fun retiredServiceErrorCannotCloseTheReplacement() {
        val face = FaceunlockLavaModule(null)
        ReflectionHelpers.setField(face, "faceLockHelper", null)
        fun start(): FaceunlockLavaModule.ProxyListener {
            face.authenticate(null, null, listener, null)
            return ReflectionHelpers.getField(face, "facelockProxyListener")
        }
        val old = start()
        val current = start()
        old.onAuthenticationError()
        old.onServiceUnavailable()
        assertTrue(events.isEmpty())
        assertSame(current, ReflectionHelpers.getField<Any>(face, "facelockProxyListener"))
        current.onServiceUnavailable()
        assertEquals(listOf("terminal:HARDWARE_UNAVAILABLE"), events)
        assertNull(ReflectionHelpers.getField<Any?>(face, "facelockProxyListener"))
    }

    @Test fun unknownLavaErrorsDoNotImplyALockout() {
        val face = FaceunlockLavaModule(null)
        expect(0, "terminal:UNKNOWN") { parent ->
            val callback = face.ProxyListener(null, RestartPredicatesImpl.defaultPredicate(), parent,
                face.ownAuthenticationRequest(listener, parent))
            callback.onAuthenticationError()
            callback.onAuthenticationSucceeded(null)
        }
    }

    @Test fun legacyHuaweiAndHonorDeliverTerminalSdkErrorsOnce() {
        val huawei = HuaweiFaceUnlockModule(null)
        val honor = HihonorFaceUnlockModule(null)
        val hw = HuaweiFaceRecognizeManager()
        val hn = HihonorFaceRecognizeManager()
        val hwEvents = ReflectionHelpers.getField<HuaweiEvents>(hw, "mFRCallback")
        val hnEvents = ReflectionHelpers.getField<HonorEvents>(hn, "mFRCallback")
        // Feed raw RESULT, BUSY and OUT_OF_MEM messages to the SDK bridge and its real module callback.
        for ((message, value, event) in listOf(
            Triple(1, 10, "terminal:NO_BIOMETRICS_REGISTERED"),
            Triple(1, 13, "terminal:HARDWARE_UNAVAILABLE"),
            Triple(1, 2, "cancel:CANCELED"), Triple(1, 4, "terminal:TIMEOUT"),
            Triple(1, 1009, "terminal:UNKNOWN"), Triple(1, 100, "terminal:UNKNOWN"),
            Triple(4, 0, "terminal:HARDWARE_UNAVAILABLE"), Triple(5, 0, "terminal:HARDWARE_UNAVAILABLE")
        )) {
            expect(value, event) { parent ->
                val id = hw.beginAuthentication(legacyCallback(huawei, parent) as HuaweiFaceManager.AuthenticatorCallback)
                hwEvents.onCallbackEvent(id, 2, message, value)
                hwEvents.onCallbackEvent(id, 2, 1, 0)
            }
            expect(value, event) { parent ->
                val id = hn.beginAuthentication(legacyCallback(honor, parent) as HihonorFaceManager.AuthenticatorCallback)
                hnEvents.onCallbackEvent(id, 2, message, value)
                hnEvents.onCallbackEvent(id, 2, 1, 0)
            }
        }
    }

    private fun legacyCallback(module: AbstractBiometricModule, parent: CancellationSignal): Any {
        val callback = module.javaClass.declaredClasses.single { it.simpleName == "AuthCallbackLegacy" }
        return callback.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(module, null, null, CancellationSignal(), module.ownAuthenticationRequest(listener, parent))
    }

    @Test fun queuedVoiceMismatchWinsOverLateSuccessCancellationAndFeedback() {
        val pending = ArrayDeque<Runnable>()
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_VOICE, null, null, { pending.add(it) }, { it.run() })
        val sessions = ReflectionHelpers.getField<SoftwareBiometricSessionGuard>(module, "sessionGuard")
        expect(14, "terminal:AUTHENTICATION_FAILED") { parent ->
            ReflectionHelpers.setField(module, "originalCancellationSignal", parent)
            val callback = module.AuthCallback(null, RestartPredicatesImpl.defaultPredicate(), CancellationSignal(),
                module.ownAuthenticationRequest(listener, parent), sessions.start(), null)
            callback.onAuthenticationError(14, null)
            callback.onAuthenticationFailed()
            callback.onAuthenticationHelp(1, "stale hint")
            callback.onAuthenticationSucceeded(null)
            callback.onAuthenticationCancelled()
            callback.onAuthenticationError(5, null)
            assertTrue(events.isEmpty())
            pending.single().run()
        }
    }

    @Test fun softwareProviderPreservesCancelAndRejectsLookalikes() {
        val module = SoftwareBiometricModule(BiometricMethod.CUSTOM_VOICE, null, null, { it.run() }, { it.run() })
        val sessions = ReflectionHelpers.getField<SoftwareBiometricSessionGuard>(module, "sessionGuard")
        for ((code, event) in mapOf(
            5 to "cancel:CANCELED", 10 to "cancel:CANCELED_BY_USER",
            8 to "terminal:UNKNOWN", 14 to "terminal:AUTHENTICATION_FAILED",
            1007 to "terminal:UNKNOWN", 1010 to "terminal:UNKNOWN", 1013 to "terminal:UNKNOWN"
        )) expect(code, event) { parent ->
            ReflectionHelpers.setField(module, "originalCancellationSignal", parent)
            module.AuthCallback(null, RestartPredicatesImpl.defaultPredicate(), CancellationSignal(),
                module.ownAuthenticationRequest(listener, parent),
                sessions.start(), null).onAuthenticationError(code, null)
        }
    }
}
