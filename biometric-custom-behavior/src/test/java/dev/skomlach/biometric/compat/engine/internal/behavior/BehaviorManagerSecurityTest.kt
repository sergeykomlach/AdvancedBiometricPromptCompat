package dev.skomlach.biometric.compat.engine.internal.behavior

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [CaptureInputManager::class])
class BehaviorManagerSecurityTest {
    private companion object {
        // Robolectric rewinds elapsedRealtime between methods. The real replay history spans the process.
        var previousElapsed = 0L
    }

    @org.junit.Before fun advancePastPreviousClock() {
        context.connectInput(SCREEN, android.view.InputDevice.SOURCE_TOUCHSCREEN)
        context.connectInput(KEYBOARD, android.view.InputDevice.SOURCE_KEYBOARD,
            android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(previousElapsed + 1L))
    }

    private val context = RuntimeEnvironment.getApplication()
    private val cancel = CancellationSignal()
    private val flag = BiometricPromptCompat::class.java.getDeclaredField("reference")
        .apply { isAccessible = true }.get(null) as java.util.concurrent.atomic.AtomicBoolean
    private val originalFlag = flag.get()

    private fun sample(phrase: String) = BehaviorSample(BehaviorMode.TYPING, phrase,
        listOf(0L, 120L, 270L, 420L, 610L), listOf(60L, 190L, 345L, 500L, 705L), emptyList())

    private fun manager(sample: BehaviorSample?, worker: Executor = Executor(Runnable::run),
        source: BehaviorSource = BehaviorSource.KEYS): BehaviorBiometricManager {
        val id = java.util.UUID.randomUUID().toString()
        val store = BehaviorTemplateStore { context.getSharedPreferences("templates_$id", Context.MODE_PRIVATE) }
        if (sample != null) {
            val session = store.newWorkSession()
            try {
                store.save(null, (1L..3L).map { delta ->
                    sample.copy(keyUpTimesMs = sample.keyUpTimesMs.map { it + delta })
                }, "owner", source, session)
            } finally { session.complete() }
        }
        return BehaviorBiometricManager(context, store, worker).also { manager ->
            // Exercise the real manager with real preferences, without pretending to emulate Keystore.
            manager.javaClass.getDeclaredField("prefs\$delegate").apply { isAccessible = true }.set(manager,
                lazy { context.getSharedPreferences("lockout_$id", Context.MODE_PRIVATE) })
        }
    }

    private fun prepared(sample: BehaviorSample, enrollment: Boolean = false): Bundle {
        val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(800))
        return sealBehaviorExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "owner") },
            sample, enrollment, token, SystemClock.elapsedRealtime(), BehaviorSource.KEYS)!!
    }

    private class Result(private val onGood: () -> Unit = {}) :
        AbstractSoftwareBiometricManager.AuthenticationCallback() {
        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (helpMsgId == AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ACQUIRED_GOOD) onGood()
        }
        var successes = 0
        var errorCode: Int? = null
        var errors = 0
        var cancellations = 0
        override fun onAuthenticationCancelled() { cancellations++ }
        override fun onAuthenticationSucceeded(result: AbstractSoftwareBiometricManager.AuthenticationResult?) { successes++ }
        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) { errorCode = errMsgId; errors++ }
    }

    @After fun cleanup() {
        cancel.cancel()
        flag.set(originalFlag)
        shadowOf(Looper.getMainLooper()).idle()
        previousElapsed = SystemClock.elapsedRealtime()
    }

    @Test fun replacementCancelsDelayedResultWithoutDetachingTheNextRequest() {
        val enrolled = sample("alpha")
        val tasks = ArrayDeque<Runnable>()
        val manager = manager(enrolled, Executor { tasks.addLast(it) })
        val first = Result()
        val second = Result()
        val replacement = CancellationSignal()
        manager.authenticate(null, 0, cancel, first, null, prepared(enrolled))
        tasks.removeFirst().run() // First success is queued on the result handler.
        manager.authenticate(null, 0, replacement, second, null, prepared(enrolled))
        // Leave the second capture queued while the first cancellation is delivered.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, first.cancellations)
        cancel.cancel()
        replacement.cancel()
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1, first.cancellations)
        assertEquals(1, second.cancellations)
        assertEquals(0, first.successes + first.errors + second.successes + second.errors)
    }

    @Test fun overlappingHardwareKeysSurviveProfileStorageReplayChecksAndAuthentication() {
        val probe = sample("order").copy(keyUpTimesMs = listOf(235L, 190L, 345L, 770L, 705L))
        val actual = manager(probe, source = BehaviorSource.HARDWARE)
        val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(800))
        val extras = checkNotNull(sealBehaviorExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "owner") },
            probe, false, token, SystemClock.elapsedRealtime(), BehaviorSource.HARDWARE))
        val result = Result()
        actual.authenticate(null, 0, cancel, result, null, extras)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(1, result.successes)
        assertEquals(0, result.errors)
    }

    @Test fun realManagerUsesSealedSampleInsteadOfSubstitutedRawInput() {
        val enrolled = sample("alpha")
        val extras = prepared(enrolled).apply {
            putString(BehaviorSample.EXTRA_BEHAVIOR_MODE, "TYPING")
            putString(BehaviorSample.EXTRA_BEHAVIOR_PHRASE, "wrong")
            putLongArray(BehaviorSample.EXTRA_BEHAVIOR_KEY_DOWNS, longArrayOf(0, 0, 0))
        }
        val result = Result()
        manager(enrolled).authenticate(null, 0, cancel, result, null, extras)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals("error=${result.errorCode}", 1, result.successes)
        assertEquals(0, result.errors)
    }

    @Test fun fallbackToEarlierReferencesChecksTheActualFinalCaptureClock() {
        val actual = manager(null)
        val source = BehaviorSource.HARDWARE
        val policy = EnrollmentPolicy.EXTENDED
        val original = ExtendedEnrollmentTest.original
        val attempts = original + (3..5).map { ExtendedEnrollmentTest.attempt(it, 65) }
        val pending = attempts.dropLast(1).fold(BehaviorMatcher.EnrollmentStep(emptyList())) { step, next ->
            requireNotNull(step.advance(next, source, policy))
        }
        assertEquals(1, pending.additionalSamplesRequired)
        val last = attempts.last()
        val duration = last.keyUpTimesMs.last() + 10L
        assertTrue(original.last().keyUpTimesMs.last() > duration)
        val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(duration))
        val extras = actual.getEnrollBundle("fallback").apply { putString(BehaviorAccount.EXTRA_ID, "owner") }
        val sealed = sealBehaviorExtras(extras, last, true, token, SystemClock.elapsedRealtime(),
            source, pending, policy)!!
        val result = Result()
        actual.authenticate(null, 0, cancel, result, null, sealed)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(1, result.successes)
        assertEquals(listOf("fallback"), actual.getEnrolls().toList())
    }

    @Test fun enrollmentIsAtomicAndOnlyItsOwnMeasuredSourceCanMatch() {
        val actual = manager(null)
        val base = sample("omega")
        fun attempt(enroll: Boolean, offset: Long, previous: List<BehaviorSample> = emptyList()): Result {
            val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(800))
            val extras = Bundle().apply {
                putString(BehaviorAccount.EXTRA_ID, "scope")
                if (enroll) putAll(actual.getEnrollBundle("fresh"))
            }
            val probe = base.copy(keyUpTimesMs = base.keyUpTimesMs.map { it + offset })
            val sealed = sealBehaviorExtras(extras, probe, enroll, token, SystemClock.elapsedRealtime(),
                BehaviorSource.KEYS, BehaviorMatcher.EnrollmentStep(previous))!!
            val result = Result()
            actual.authenticate(null, 0, CancellationSignal(), result, null, sealed)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            return result
        }
        assertEquals(1, attempt(true, 0).errors)
        assertTrue(actual.getEnrolls().isEmpty())
        val previous = listOf(base, base.copy(keyUpTimesMs = base.keyUpTimesMs.map { it + 1 }))
        assertEquals(1, attempt(true, 2, previous).successes)
        assertEquals(listOf("fresh"), actual.getEnrolls().toList())
        assertEquals(1, attempt(false, 4).successes)
        actual.remove(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "another") })
        assertEquals(listOf("fresh"), actual.getEnrolls().toList())
        actual.remove(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "scope") })
        assertTrue(actual.getEnrolls().isEmpty())
    }

    @Test fun anotherAccountOrMissingAccountCannotConsumeAnOwnersCapture() {
        for (other in listOf("other", null, "owner ")) {
            val enrolled = sample("bravo")
            val payload = prepared(enrolled).apply { putString(BehaviorAccount.EXTRA_ID, other) }
            val result = Result()
            manager(enrolled).authenticate(null, 0, CancellationSignal(), result, null, payload)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertEquals(0, result.successes)
            assertEquals(1, result.errors)
            assertNull(BehaviorCaptureSessionRegistry.token(payload.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)))
        }
    }

    @Test fun sameInputCannotMatchAnotherAccountsProfileOrAnotherSource() {
        val enrolled = sample("hotel")
        val actual = manager(enrolled)
        for ((id, source) in listOf("other" to BehaviorSource.KEYS, "owner" to BehaviorSource.HARDWARE)) {
            val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(800))
            val payload = sealBehaviorExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, id) },
                enrolled.copy(keyUpTimesMs = enrolled.keyUpTimesMs.map { it + source.ordinal }), false,
                token, SystemClock.elapsedRealtime(), source)!!
            val result = Result()
            actual.authenticate(null, 0, CancellationSignal(), result, null, payload)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertEquals(0, result.successes)
            assertEquals(1, result.errors)
        }
    }

    @Test fun roleMismatchCannotFallbackToValidRawInput() {
        val enrolled = sample("bravo")
        val extras = buildBehaviorExtras(null, enrolled.mode, enrolled.phrase,
            enrolled.keyDownTimesMs.toLongArray(), enrolled.keyUpTimesMs.toLongArray(), floatArrayOf(), false)
        // buildBehaviorExtras removes handles for the legacy path; retain the stolen enrollment handle explicitly.
        val sealed = prepared(enrolled, true)
        extras.putLong(EXTRA_BEHAVIOR_SESSION_NONCE, sealed.getLong(EXTRA_BEHAVIOR_SESSION_NONCE))
        val result = Result()
        manager(enrolled).authenticate(null, 0, cancel, result, null, extras)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
    }

    @Test fun losingTheRequiredSourceDuringResultDelayRejectsTheMatch() {
        val enrolled = sample("quick")
        val actual = manager(enrolled)
        val result = Result()
        actual.authenticate(null, 0, cancel, result, null, prepared(enrolled))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, result.errors)
        assertEquals(0, result.successes)
        context.captureDevices().removeInputDevice(SCREEN)
        // A physical keyboard remains available, but the sample came from measured touch keys.
        assertTrue(actual.isHardwareDetected())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, result.errorCode)
    }

    @Test fun settingsChangeInGoodCallbackRejectsQueuedSuccess() {
        val enrolled = sample("tulip")
        val result = Result { dev.skomlach.common.protection.A11yDetection.clearCache() }
        manager(enrolled).authenticate(null, 0, cancel, result, null, prepared(enrolled))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, result.errorCode)
    }

    @Test fun sourceLossInGoodCallbackRejectsQueuedSuccess() {
        val enrolled = sample("maple")
        val result = Result { context.captureDevices().removeInputDevice(SCREEN) }
        manager(enrolled).authenticate(null, 0, cancel, result, null, prepared(enrolled))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, result.errorCode)
    }

    @Test fun cancellationInGoodCallbackWinsOverQueuedSuccess() {
        val enrolled = sample("birch")
        val result = Result { cancel.cancel() }
        manager(enrolled).authenticate(null, 0, cancel, result, null, prepared(enrolled))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(1, result.cancellations)
        assertEquals(0, result.successes + result.errors)
    }

    @Test fun accessibilityChangeBetweenMatchAndDeliveryRejectsSuccess() {
        val enrolled = sample("brisk")
        val result = Result()
        manager(enrolled).authenticate(null, 0, cancel, result, null, prepared(enrolled))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, result.errors)
        assertEquals(0, result.successes)
        dev.skomlach.common.protection.A11yDetection.clearCache()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, result.errorCode)
    }

    @Test fun knownHookBetweenMatchingAndDelayedDeliveryRejectsSuccess() {
        val enrolled = sample("delta")
        val result = Result()
        manager(enrolled).authenticate(null, 0, cancel, result, null, prepared(enrolled))
        assertEquals(0, result.errors)
        flag.set(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
    }

    @Test fun workerUsesOwnedInputAfterCallerClearsItsBundle() {
        val enrolled = sample("tango")
        val extras = prepared(enrolled)
        val tasks = ArrayDeque<Runnable>()
        val result = Result()
        manager(enrolled, Executor(tasks::addLast)).authenticate(null, 0, cancel, result, null, extras)
        extras.clear()
        tasks.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(1, result.successes)
        assertEquals(0, result.errors)
    }

    @Test fun matchingRawPayloadCannotAuthenticateEvenWithARawProfile() {
        val enrolled = sample("tango")
        val downs = enrolled.keyDownTimesMs.toLongArray()
        val ups = enrolled.keyUpTimesMs.toLongArray()
        val extras = buildBehaviorExtras(null, enrolled.mode, enrolled.phrase, downs, ups, floatArrayOf(), false)
            .apply { putString(BehaviorAccount.EXTRA_ID, "owner") }
        val tasks = ArrayDeque<Runnable>()
        val result = Result()
        manager(enrolled, Executor(tasks::addLast), BehaviorSource.RAW)
            .authenticate(null, 0, cancel, result, null, extras)
        extras.clear()
        downs.fill(0L)
        ups.fill(0L)
        tasks.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(0, result.successes)
        assertEquals(1, result.errors)
    }
}
