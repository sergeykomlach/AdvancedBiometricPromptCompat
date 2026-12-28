package dev.skomlach.biometric.compat.engine.internal.behavior

import android.app.Activity
import android.os.Bundle
import android.view.InputDevice
import android.text.InputType
import android.widget.EditText
import dev.skomlach.biometric.compat.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [CaptureInputManager::class])
class BehaviorCaptureBindingTest {
    @org.junit.Before fun connectDevices() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        app.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        app.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
    }

    @Test fun concurrentBindingsCannotRestorePrivacySettingsWhileAnotherCaptureUsesTheField() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get()).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE }
        val original = input.inputType
        val firstBuilder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        val secondBuilder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        val first = BehaviorCaptureBinding(firstBuilder, BehaviorMode.TYPING, onReady = {})
        val second = BehaviorCaptureBinding(secondBuilder, BehaviorMode.TYPING, onReady = {})
        try {
            first.start()
            assertThrows(IllegalStateException::class.java) { second.start() }
            second.close()
            assertEquals(BehaviorAuthMode.EXPLICIT, secondBuilder.getBehaviorAuthMode())
            assertFalse(input.isSaveEnabled)
            assertEquals(0, input.inputType and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)
            first.close()
            assertTrue(input.isSaveEnabled)
            assertEquals(original, input.inputType)
        } finally {
            first.close(); second.close(); firstBuilder.release(); secondBuilder.release()
            activity.pause().stop().destroy(); BiometricPromptCompat.apiEnabled(true)
        }
    }

    @Test fun signatureContainerHasOneCaptureOwnerAndFailedSecondStartDoesNotDetachIt() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val pad = android.widget.FrameLayout(activity.get())
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorSignatureContainer(pad)
        val first = BehaviorCaptureBinding(builder, BehaviorMode.SIGNATURE, onReady = {})
        val second = BehaviorCaptureBinding(builder, BehaviorMode.SIGNATURE, onReady = {})
        try {
            first.start()
            builder.setBehaviorAuthMode(BehaviorAuthMode.EXPLICIT)
            assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
            assertThrows(IllegalStateException::class.java) { second.start() }
            assertEquals(1, pad.childCount)
            assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
            first.close()
            assertEquals(BehaviorAuthMode.EXPLICIT, builder.getBehaviorAuthMode())
            assertEquals(0, pad.childCount)
        } finally {
            first.close(); second.close(); builder.release(); activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    private fun withTypingEnrollment(block: (EditText, BiometricPromptCompat.Builder) -> Unit) {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get())
        activity.get().setContentView(input)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
            .setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "customer-1") })
        try {
            block(input, builder)
        } finally {
            builder.release()
            activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    @Test fun enrollmentRequiresThreeConsistentTextCapturesAndRestartsDiscardProgress() {
        withTypingEnrollment { input, builder ->
            var payload: Bundle? = null
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, true, onReady = { payload = it }).use { binding ->
                binding.start()
                fun type(delta: Long): Boolean {
                    input.text.clear()
                    repeat(5) { input.typePhysicalKey(it, delta) }
                    return binding.submit()
                }
                assertFalse(type(0))
                assertEquals(1, binding.collectedSamples)
                assertFalse(type(0))
                assertEquals(1, binding.collectedSamples)
                binding.restart()
                assertEquals(0, binding.collectedSamples)
                assertFalse(type(1))
                assertFalse(type(2))
                assertNull(payload)
                assertTrue(type(3))
                val nonce = payload!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
                val batch = BehaviorCaptureSessionRegistry.consumeCapture(nonce,
                    android.os.SystemClock.elapsedRealtime(), true)!!
                assertEquals("customer-1", batch.account)
                assertEquals(BehaviorSource.HARDWARE, batch.source)
                assertEquals(3, batch.samples.size)
                assertTrue(batch.samples.all { it.keyDownTimesMs.zip(it.keyUpTimesMs).all { (down, up) -> down < up } })
            }
        }
    }

    @Test fun adaptiveEnrollmentNeverPublishesAPracticeBatchOrReusesTheSkippedAttempt() {
        withTypingEnrollment { input, builder ->
            var payload: Bundle? = null
            var errors = 0
            val binding = BehaviorCaptureBinding(builder, BehaviorMode.TYPING, enroll = true,
                onReady = { payload = it }, onError = { errors++ }).enableAdaptiveEnrollment()
            binding.use {
                binding.start()
                assertThrows(IllegalStateException::class.java) { binding.enableAdaptiveEnrollment() }
                fun type(delta: Long, gap: Long = 0): Boolean {
                    input.text.clear()
                    repeat(10) { i ->
                        input.typePhysicalKey(i, delta)
                        ShadowSystemClock.advanceBy(Duration.ofMillis(gap))
                    }
                    return binding.submit()
                }
                fun practice() {
                    assertFalse(type(0))
                    assertFalse(type(1))
                    assertFalse(type(2, 170))
                    assertEquals(2, binding.collectedSamples)
                    assertTrue(binding.needsAdditionalSample)
                    assertNull(payload)
                    assertFalse(builder.getExtras()!!.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE))
                }
                practice()
                binding.restart()
                assertFalse(binding.needsAdditionalSample)
                assertEquals(0, binding.collectedSamples)
                practice()
                assertEquals(0, errors)
                assertFalse(type(0))
                assertTrue(binding.needsAdditionalSample)
                assertEquals(1, errors)
                assertTrue(type(3))
                assertFalse(binding.needsAdditionalSample)
                val nonce = payload!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
                val batch = BehaviorCaptureSessionRegistry.consumeCapture(
                    nonce, android.os.SystemClock.elapsedRealtime(), true)!!
                assertNull(batch.practiceSample)
                assertEquals(listOf(61L, 62L, 63L), batch.samples.map {
                    it.keyUpTimesMs.first() - it.keyDownTimesMs.first()
                })
                assertNull(BehaviorCaptureSessionRegistry.consumeCapture(
                    nonce, android.os.SystemClock.elapsedRealtime(), true))
            }
            assertFalse(binding.needsAdditionalSample)
        }
    }

    @Test fun longerPracticeReportsRemainingCapturesWithoutPublishingPartialData() {
        withTypingEnrollment { input, builder ->
            var ready = 0
            val errors = mutableListOf<CharSequence>()
            val binding = BehaviorCaptureBinding(builder, BehaviorMode.TYPING, true,
                onReady = { ready++ }, onError = { errors.add(it) }).enableExtendedAdaptiveEnrollment()
            binding.use {
                binding.start()
                assertThrows(IllegalStateException::class.java) { binding.enableExtendedAdaptiveEnrollment() }
                fun type(sample: BehaviorSample): Boolean {
                    input.text.clear()
                    val down = sample.keyDownTimesMs
                    down.indices.forEach { i ->
                        val duration = sample.keyUpTimesMs[i] - down[i]
                        input.typePhysicalKey(i, duration - 60L - i * 5L)
                        if (i < down.lastIndex) {
                            val wait = down[i + 1] - sample.keyUpTimesMs[i] - (80L + i * 12L)
                            check(wait >= 0)
                            ShadowSystemClock.advanceBy(Duration.ofMillis(wait))
                        }
                    }
                    return binding.submit()
                }
                val attempts = ExtendedEnrollmentTest.original + ExtendedEnrollmentTest.practice
                attempts.take(4).forEach { assertFalse(type(it)) }
                assertEquals(2, binding.additionalSamplesRequired)
                binding.restart()
                assertEquals(0, binding.additionalSamplesRequired)
                assertEquals(0, binding.collectedSamples)
                attempts.take(5).forEachIndexed { index, sample ->
                    assertFalse(type(sample))
                    assertEquals(listOf(0, 0, 3, 2, 1)[index], binding.additionalSamplesRequired)
                    assertEquals(index >= 2, binding.needsAdditionalSample)
                    assertEquals(0, ready)
                    assertFalse(builder.getExtras()!!.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE))
                }
                assertTrue(errors.isEmpty())
                assertFalse(type(attempts[3]))
                assertEquals(1, errors.size)
                assertEquals(1, binding.additionalSamplesRequired)
                assertTrue(type(attempts.last()))
                assertEquals(0, binding.additionalSamplesRequired)
                assertEquals(3, binding.collectedSamples)
                assertEquals(1, ready)
                val nonce = builder.getExtras()!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
                val data = BehaviorCaptureSessionRegistry.consumeCapture(
                    nonce, android.os.SystemClock.elapsedRealtime(), true)!!
                assertTrue(data.step.extendedSelection)
                assertEquals(3, data.samples.size)
                assertNull(data.practiceSample)
                assertNull(BehaviorCaptureSessionRegistry.consumeCapture(
                    nonce, android.os.SystemClock.elapsedRealtime(), true))
            }
        }
    }

    @Test fun consumerCanCaptureAndSubmitWithoutLibraryUi() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        activity.get().setContentView(input)
        val original = input.inputType
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        var payload: Bundle? = null
        var calls = 0
        try {
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = { payload = it; calls++ }).use { binding ->
                assertThrows(IllegalStateException::class.java) { binding.enableAdaptiveEnrollment() }
                binding.start()
                assertEquals(0, input.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
                repeat(5) { input.typePhysicalKey(it) }
                assertTrue(binding.submit())
                binding.submit()
                assertEquals(1, calls)
                assertFalse("Capture transport must not expose the phrase", payload!!.containsKey(BehaviorSample.EXTRA_BEHAVIOR_PHRASE))
                assertNotNull(BehaviorCaptureSessionRegistry.token(payload!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)))
                assertEquals("abcde", BehaviorCaptureSessionRegistry.consumeSample(
                    payload!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE), android.os.SystemClock.elapsedRealtime(), false)!!.phrase)
                assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
            }
            assertEquals(original, input.inputType)
            assertEquals("abcde", input.text.toString())
            assertEquals(BehaviorAuthMode.EXPLICIT, builder.getBehaviorAuthMode())
        } finally {
            builder.release(); activity.pause().stop().destroy(); BiometricPromptCompat.apiEnabled(true)
        }
    }
}
