package dev.skomlach.biometric.compat.engine.internal.behavior

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.utils.ScreenProtection
import dev.skomlach.biometric.custom.behavior.R
import dev.skomlach.common.protection.A11yDetection
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, qualifiers = "en", shadows = [CaptureInputManager::class])
class BehaviorCaptureControllerTest {
    private val activityController = Robolectric.buildActivity(Activity::class.java).setup()
    private val context = activityController.get()
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val host = LinearLayout(context).apply { id = R.id.dialogLayout }
    private val container = FrameLayout(context).apply { id = R.id.auth_content_container }
    // Isolate capture UI from global hardware discovery and background provider warmup.
    private val builder = run {
        BiometricPromptCompat.apiEnabled(false)
        BiometricPromptCompat.Builder(BiometricAuthRequest.default())
    }
    private lateinit var controller: BehaviorCaptureController
    private var readyCount = 0
    private var touchStart = 0L

    @org.junit.Before fun connectScreen() {
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
    }

    private fun install(
        externalInput: TextView? = null,
        externalPad: ViewGroup? = null,
        hostAction: Button? = null,
        dispatchMain: (Runnable) -> Unit = Runnable::run
    ) {
        host.addView(container, ViewGroup.LayoutParams(600, 160))
        hostAction?.let(host::addView)
        root.addView(host)
        context.setContentView(root)
        builder.setBehaviorTypingView(externalInput)
        builder.setBehaviorSignatureContainer(externalPad)
        controller = BehaviorCaptureController(root, builder, false,
            dispatchBackground = Runnable::run, dispatchMain = dispatchMain) { readyCount++ }
        if (hostAction == null) controller.install() else controller.installIn(container, hostAction)
    }

    @After fun dispose() {
        if (::controller.isInitialized) controller.dispose()
        builder.release()
        activityController.pause().stop().destroy()
        BiometricPromptCompat.apiEnabled(true)
    }

    @Test fun automaticallyShowsCaptureWithoutActivationButtonOrHidingHost() {
        install()
        assertEquals(View.VISIBLE, host.visibility)
        assertFalse(views().filterIsInstance<TextView>().any { it.text.toString() == "B" })
        assertTrue(views().filterIsInstance<Button>().any { it.text.toString() == "Verify" })
    }

    @Test fun accessibleAlternativeInvokesOnlyTheHostActionWithoutSubmittingEvidence() {
        var selected = 0
        val hostAction = Button(context).apply {
            text = "Verify another way"
            setOnClickListener { selected++ }
        }
        install(hostAction = hostAction)
        val alternate = views().filterIsInstance<Button>().single { it !== hostAction && it.text == hostAction.text }

        assertEquals(View.GONE, hostAction.visibility)
        assertTrue(alternate.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, selected)
        assertEquals(0, readyCount)
        assertFalse(controller.consumePrepared())
        assertNull(builder.getExtras()?.get(BehaviorSample.EXTRA_BEHAVIOR_PHRASE))

        controller.dispose()
        assertEquals(View.VISIBLE, hostAction.visibility)
    }

    @Test fun knownCompromiseStopsCaptureInsteadOfCollectingSensitiveInput() {
        val flag = BiometricPromptCompat::class.java.getDeclaredField("reference")
            .apply { isAccessible = true }.get(null) as java.util.concurrent.atomic.AtomicBoolean
        val original = flag.get()
        try {
            install()
            flag.set(true)
            touch(key("a"), MotionEvent.ACTION_DOWN)
            touch(key("a"), MotionEvent.ACTION_UP)
            assertEquals("", views().filterIsInstance<EditText>().single().text.toString())
        } finally { flag.set(original) }
    }

    @Test fun typingCaptureDisablesCompletionAndRestoresCallerConfiguration() {
        val original = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
        val input = EditText(context).apply { inputType = original; setText("caller text") }
        install(externalInput = input)
        assertEquals(0, input.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals(0, input.inputType and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)
        assertTrue(input.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertTrue(input.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
        controller.dispose()
        assertEquals(original, input.inputType)
        assertEquals("caller text", input.text.toString())
    }

    @Test fun typingCaptureDetachesAndRestoresAutoCompleteAdapter() {
        val adapter = ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, listOf("alpha", "beta"))
        val input = AutoCompleteTextView(context).apply { setAdapter(adapter); setText("al") }
        install(externalInput = input)
        assertNull(input.adapter)
        controller.dispose()
        assertSame(adapter, input.adapter)
        assertEquals("al", input.text.toString())
    }

    @Test fun closeAndReopenDoesNotReuseAnAttachedInputView() {
        install()
        controller.dispose()
        controller = BehaviorCaptureController(root, builder, false,
            dispatchBackground = Runnable::run, dispatchMain = Runnable::run) { readyCount++ }
        controller.install()
        assertEquals(1, views().filterIsInstance<EditText>().size)
        assertTrue(views().filterIsInstance<Button>().any { it.text.toString() == "Verify" })
    }

    @Test fun compactWindowKeepsSubmitOutsideScrollableBody() {
        install()
        root.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val submit = views().filterIsInstance<Button>().first { it.text.toString() == "Verify" }
        val scroll = views().filterIsInstance<ScrollView>().single()
        assertTrue(root.measuredHeight <= 320)
        assertTrue(scroll.height > 0)
        assertTrue(submit.isShown)
        assertFalse(generateSequence(submit.parent) { it.parent }.any { it === scroll })
        val top = IntArray(2).also { root.getLocationOnScreen(it) }[1]
        val bottom = IntArray(2).also { submit.getLocationOnScreen(it) }[1] + submit.height
        assertTrue("Submit must fit in the compact host", bottom <= top + root.height)
    }

    @Test fun compactWindowKeepsCancelVisibleWhileCaptureScrolls() {
        val hostAction = Button(context).apply {
            text = "Cancel"
            setOnClickListener { }
        }
        install(hostAction = hostAction)
        val cancel = views().filterIsInstance<Button>().single { it !== hostAction && it.text == hostAction.text }
        val scroll = views().filterIsInstance<ScrollView>().single()
        container.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.AT_MOST))
        container.layout(0, 0, container.measuredWidth, container.measuredHeight)
        assertTrue(cancel.width > 0)
        assertTrue(scroll.height > 0)
        assertTrue(cancel.height >= 48 * context.resources.displayMetrics.density)
        val bounds = android.graphics.Rect()
        for (offset in listOf(0, scroll.getChildAt(0).height)) {
            scroll.scrollTo(0, offset)
            cancel.getDrawingRect(bounds)
            container.offsetDescendantRectToMyCoords(cancel, bounds)
            assertTrue(bounds.top >= 0 && bounds.bottom <= container.height)
            assertTrue(bounds.left >= 0 && bounds.right <= container.width)
        }
    }

    @Test fun cancelledKeyInvalidatesCaptureAndModeChangeKeepsErrorVisible() {
        install()
        val key = key("a")
        touch(key, MotionEvent.ACTION_DOWN)
        touch(key, MotionEvent.ACTION_CANCEL)
        val error = views().filterIsInstance<TextView>().firstOrNull {
            it.visibility == View.VISIBLE && it.text.toString().contains("interrupted")
        }
        assertNotNull("Cancellation must visibly require restart", error)
        views().filterIsInstance<RadioButton>().first { it.text.toString() == "Signature" }.performClick()
        assertEquals(View.VISIBLE, error!!.visibility)
        assertEquals("", views().filterIsInstance<EditText>().single().text.toString())
    }

    @Test fun restartClearsInputAndAllowsNewTouchAfterInvalidation() {
        install()
        touch(key("a"), MotionEvent.ACTION_DOWN)
        touch(key("a"), MotionEvent.ACTION_CANCEL)
        views().filterIsInstance<Button>().first { it.text.toString() == "Restart" }.performClick()
        touch(key("b"), MotionEvent.ACTION_DOWN)
        touch(key("b"), MotionEvent.ACTION_UP)
        assertEquals("b", views().filterIsInstance<EditText>().single().text.toString())
    }

    @Test fun fullyObscuredTouchInvalidatesBeforeFrameworkDiscardsEvent() {
        install()
        touch(key("a"), MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED)
        touch(key("b"), MotionEvent.ACTION_DOWN)
        touch(key("b"), MotionEvent.ACTION_UP)
        assertEquals("", views().filterIsInstance<EditText>().single().text.toString())
        assertTrue(views().filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text.toString().contains("obscured")
        })
    }

    @Test fun signatureOverflowRejectsTheWholeStrokeAndRestartAllowsExactlyTheLimit() {
        val externalPad = FrameLayout(context)
        install(externalPad = externalPad)
        val pad = externalPad.getChildAt(0)
        views().filterIsInstance<RadioButton>().first { it.text.toString() == "Signature" }.performClick()
        val submit = views().filterIsInstance<Button>().first { it.text.toString() == "Verify" }
        fun draw(count: Int) {
            touch(pad, MotionEvent.ACTION_DOWN)
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            val now = SystemClock.uptimeMillis()
            val move = motion(MotionEvent.ACTION_MOVE)
            try {
                repeat(count - 2) { i ->
                    move.addBatch(now, (i % 90).toFloat(), if (i % 2 == 0) 80f else 20f, 1f, 1f, 0)
                }
                assertEquals(count - 2, move.historySize)
                pad.dispatchTouchEvent(move)
            } finally {
                move.recycle()
            }
            touch(pad, MotionEvent.ACTION_UP)
        }

        draw(2_049)
        submit.performClick()
        assertEquals(0, readyCount)
        assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) == true)
        assertTrue(views().filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text.toString().contains("too long")
        })
        views().filterIsInstance<Button>().first { it.text.toString() == "Restart" }.performClick()
        draw(2_048)
        submit.performClick()
        assertEquals(1, readyCount)
        val nonce = builder.getExtras()!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
        val sample = BehaviorCaptureSessionRegistry.consumeSample(nonce, SystemClock.elapsedRealtime(), false)
        assertEquals(2_048, sample!!.strokePoints.size)
    }

    @Test fun signatureStrokeReservesScrollingUntilPenIsLifted() {
        var disallowed = false
        val externalPad = object : FrameLayout(context) {
            override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                disallowed = disallowIntercept
                super.requestDisallowInterceptTouchEvent(disallowIntercept)
            }
        }
        install(externalPad = externalPad)
        val pad = externalPad.getChildAt(0)
        touch(pad, MotionEvent.ACTION_DOWN)
        assertTrue(disallowed)
        touch(pad, MotionEvent.ACTION_MOVE)
        assertTrue(disallowed)
        touch(pad, MotionEvent.ACTION_UP)
        assertFalse(disallowed)
    }

    @Test fun keyboardOnlyDisablesTouchModesAndRestartsAfterDisconnect() {
        context.captureDevices().removeInputDevice(SCREEN)
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        install()
        assertTrue((key("Typing") as RadioButton).isChecked)
        assertFalse(key("Signature").isEnabled)
        assertFalse(key("a").isShown)
        val editor = views().filterIsInstance<EditText>().single()
        repeat(5) { editor.typePhysicalKey(it) }
        assertEquals("abcde", editor.text.toString())
        context.captureDevices().removeInputDevice(KEYBOARD)
        key("Verify").performClick()
        assertEquals(0, readyCount)
        key("Restart").performClick()
        assertFalse(key("Verify").isEnabled)
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        key("Restart").performClick()
        assertTrue(key("Signature").isEnabled)
        assertTrue(key("Verify").isEnabled)
    }

    @Test fun syntheticMouseAndUnpairedMovementInterruptTheWholeCapture() {
        val externalPad = FrameLayout(context)
        install(externalPad = externalPad)
        val pad = externalPad.getChildAt(0)
        for (input in listOf(motion(MotionEvent.ACTION_DOWN, device = -1),
            motion(MotionEvent.ACTION_DOWN, source = InputDevice.SOURCE_MOUSE),
            motion(MotionEvent.ACTION_MOVE))) {
            key("Restart").performClick()
            key("Signature").performClick()
            try { pad.onTouchEvent(input) } finally { input.recycle() }
            enterValidTypingSample()
            key("Verify").performClick()
            assertEquals(0, readyCount)
            assertTrue(views().filterIsInstance<TextView>().any {
                it.visibility == View.VISIBLE && it.text.toString().contains("interrupted")
            })
        }
    }

    @Test fun expiredCaptureCanRestartAndCollectFreshInput() {
        install()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
        touch(key("a"), MotionEvent.ACTION_DOWN)
        assertTrue(views().filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text.toString().contains("timed out")
        })
        // The root must still dispatch touches to recovery controls after invalidation.
        MotionEvent.obtain(0L, SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN, 1f, 1f, 0).let {
            try { assertTrue(overlay().onFilterTouchEventForSecurity(it)) } finally { it.recycle() }
        }
        views().filterIsInstance<Button>().first { it.text.toString() == "Restart" }.performClick()
        touch(key("a"), MotionEvent.ACTION_DOWN)
        touch(key("a"), MotionEvent.ACTION_UP)
        assertEquals("a", views().filterIsInstance<EditText>().single().text.toString())
    }

    @Test fun closingRestoresHostVisibilityAndDisposeIsIdempotent() {
        install()
        assertEquals(View.VISIBLE, host.visibility)
        controller.dispose()
        controller.dispose()
        assertEquals(0, container.childCount)
    }

    @Test fun validTypingSubmitsOnceAndDisposalClearsOnlyOwnedPayload() {
        builder.setExtras(Bundle().apply { putString("caller", "preserved") })
        install()
        enterValidTypingSample()
        val submit = views().filterIsInstance<Button>().first { it.text.toString() == "Verify" }
        submit.performClick()
        submit.performClick()
        assertEquals(1, readyCount)
        val payload = builder.getExtras()!!
        val nonce = payload.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
        assertNotNull(BehaviorCaptureSessionRegistry.token(nonce))
        assertNull(BehaviorSample.fromBundle(payload))
        val sample = BehaviorCaptureSessionRegistry.consumeSample(nonce, SystemClock.elapsedRealtime(), false)!!
        assertEquals("abcde", sample.phrase)
        assertEquals(5, sample.keyDownTimesMs.size)
        assertEquals(BehaviorQualityIssue.NONE, sample.qualityIssue())
        controller.dispose()
        assertNull(BehaviorCaptureSessionRegistry.token(nonce))
        assertEquals("preserved", builder.getExtras()!!.getString("caller"))
        assertFalse(builder.getExtras()!!.containsKey(BehaviorSample.EXTRA_BEHAVIOR_PHRASE))
        // Retained core/caller extras cannot recover a consumed or cancelled raw sample.
        assertNull(BehaviorSample.fromBundle(payload))
        assertNull(BehaviorCaptureSessionRegistry.consumeSample(nonce, SystemClock.elapsedRealtime(), false))
    }

    @Test fun asyncConsumerWaitsForCurrentChecksAndPublishesOnlyOnce() {
        val pending = ArrayDeque<Runnable>()
        val input = EditText(context)
        context.setContentView(input)
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        builder.setBehaviorTypingView(input)
        var inputs = 0
        controller = BehaviorCaptureController(input, builder, false,
            dispatchBackground = pending::addLast, dispatchMain = Runnable::run) { readyCount++ }
        controller.installConsumer(BehaviorMode.TYPING, null) { inputs++ }
        controller.restartConsumer()
        pending.removeFirst().run()
        assertEquals(0, inputs)
        pending.removeFirst().run()
        assertEquals(1, inputs)
        repeat(5) { input.typePhysicalKey(it) }
        assertFalse(controller.submitConsumer())
        assertFalse(controller.submitConsumer())
        assertEquals(0, readyCount)
        pending.removeFirst().run()
        assertTrue(pending.isEmpty())
        assertEquals(1, readyCount)
        assertTrue(controller.submitConsumer())
        assertEquals(1, readyCount)
    }

    @Test fun lateAccessibilityResultAfterTimeoutOrDisposeDoesNotActivateInput() {
        val pending = ArrayDeque<Runnable>()
        val errors = mutableListOf<CharSequence>()
        val pad = FrameLayout(context)
        context.setContentView(pad)
        builder.setBehaviorSignatureContainer(pad)
        controller = BehaviorCaptureController(pad, builder, false, onInputError = errors::add,
            dispatchBackground = pending::addLast, dispatchMain = Runnable::run) { readyCount++ }
        controller.installConsumer(BehaviorMode.SIGNATURE, null) { fail("Stale input owner") }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(context.getString(R.string.biometriccompat_behavior_help_timeout)), errors)
        pending.removeFirst().run()
        controller.restartConsumer()
        controller.dispose()
        pending.removeFirst().run()
        assertEquals(1, errors.size)
        assertEquals(0, readyCount)
    }

    @Test fun clickAloneCannotAddOrDeleteTypingEvidence() {
        install()
        key("Typing").performClick()
        val input = views().filterIsInstance<EditText>().single()
        val letter = key("a")
        letter.performClick()
        assertEquals("", input.text.toString())
        touch(letter, MotionEvent.ACTION_DOWN)
        ShadowSystemClock.advanceBy(Duration.ofMillis(65))
        touch(letter, MotionEvent.ACTION_UP)
        assertEquals("a", input.text.toString())
        letter.performClick()
        key("<").performClick()
        assertEquals("a", input.text.toString())
    }

    @Test fun spaceIsOneMeasuredCharacter() {
        install()
        key("Typing").performClick()
        for (label in listOf("a", "space", "b", "c", "d")) {
            touch(key(label), MotionEvent.ACTION_DOWN)
            ShadowSystemClock.advanceBy(Duration.ofMillis(65))
            touch(key(label), MotionEvent.ACTION_UP)
            ShadowSystemClock.advanceBy(Duration.ofMillis(90))
        }
        assertEquals("a bcd", views().filterIsInstance<EditText>().single().text.toString())
    }

    @Test fun asyncEnrollmentNotifiesHostBeforeEachSample() {
        val pending = ArrayDeque<Runnable>()
        val input = EditText(context).apply { setText("caller") }
        context.setContentView(input)
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        builder.setBehaviorTypingView(input)
        builder.setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "owner") })
        val steps = mutableListOf<Int>()
        controller = BehaviorCaptureController(input, builder, true,
            dispatchBackground = pending::addLast, dispatchMain = Runnable::run) { readyCount++ }
        controller.installConsumer(BehaviorMode.TYPING, null) {
            steps.add(controller.collectedSamples)
            input.text.clear()
        }
        assertEquals("caller", input.text.toString())
        repeat(3) { step ->
            pending.removeFirst().run()
            assertEquals(step, steps.last())
            repeat(5) { input.typePhysicalKey(it, step.toLong()) }
            assertFalse(controller.submitConsumer())
            pending.removeFirst().run()
        }
        assertEquals(listOf(0, 1, 2), steps)
        assertEquals(1, readyCount)
        assertEquals("abcde", input.text.toString())
    }

    @Test fun asyncPracticeIsAnnouncedWhenInputIsReadyAndRestartRetiresTheFourthSubmission() {
        val pending = ArrayDeque<Runnable>()
        val input = EditText(context)
        context.setContentView(input)
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        builder.setBehaviorTypingView(input)
        builder.setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "owner") })
        val steps = mutableListOf<Pair<Int, Boolean>>()
        controller = BehaviorCaptureController(input, builder, true,
            dispatchBackground = pending::addLast, dispatchMain = Runnable::run) { readyCount++ }
        controller.installConsumer(BehaviorMode.TYPING, null, EnrollmentPolicy.ADAPTIVE) {
            steps += controller.collectedSamples to controller.needsAdditionalSample
            input.text.clear()
        }
        repeat(4) { step ->
            pending.removeFirst().run()
            repeat(10) { i ->
                input.typePhysicalKey(i, step.toLong())
                if (step >= 2) ShadowSystemClock.advanceBy(Duration.ofMillis(170))
            }
            assertFalse(controller.submitConsumer())
            if (step < 3) pending.removeFirst().run()
        }
        assertEquals(listOf(0 to false, 1 to false, 2 to false, 2 to true), steps)
        controller.restartConsumer()
        pending.removeFirst().run()
        assertEquals(0, readyCount)
        assertEquals(4, steps.size)
        pending.removeFirst().run()
        assertEquals(0 to false, steps.last())
        assertFalse(builder.getExtras()!!.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE))
    }

    @Test fun changingVerificationModeDiscardsPartialInputAndItsDevice() {
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        install()
        val input = views().filterIsInstance<EditText>().single()
        input.typePhysicalKey(0)
        assertEquals("a", input.text.toString())
        key("Typing").performClick()
        assertEquals("", input.text.toString())
        enterValidTypingSample()
        key("Verify").performClick()
        assertEquals(1, readyCount)
    }

    @Test fun backspaceDuringPhysicalPressCannotOverwriteReplacementTiming() {
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        install()
        key("Typing").performClick()
        val input = views().filterIsInstance<EditText>().single()
        input.typePhysicalKey(0)
        val start = SystemClock.uptimeMillis()
        fun send(code: Int, action: Int, down: Long, at: Long) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(start + at - SystemClock.uptimeMillis()))
            input.dispatchKeyEvent(KeyEvent(start + down, start + at, action, code,
                0, 0, KEYBOARD, 30 + code, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD))
        }
        send(KeyEvent.KEYCODE_X, KeyEvent.ACTION_DOWN, 0, 0)
        send(KeyEvent.KEYCODE_DEL, KeyEvent.ACTION_DOWN, 25, 25)
        send(KeyEvent.KEYCODE_DEL, KeyEvent.ACTION_UP, 25, 60)
        assertEquals("a", input.text.toString())
        send(KeyEvent.KEYCODE_B, KeyEvent.ACTION_DOWN, 90, 90)
        send(KeyEvent.KEYCODE_X, KeyEvent.ACTION_UP, 0, 110)
        send(KeyEvent.KEYCODE_B, KeyEvent.ACTION_UP, 90, 155)
        ShadowSystemClock.advanceBy(Duration.ofMillis(90))
        for (i in 2..4) input.typePhysicalKey(i)
        key("Verify").performClick()
        assertEquals(1, readyCount)
        val nonce = builder.getExtras()!!.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
        val sample = BehaviorCaptureSessionRegistry.consumeSample(nonce, SystemClock.elapsedRealtime(), false)!!
        assertEquals("abcde", sample.phrase)
        assertEquals(65L, sample.keyUpTimesMs[1] - sample.keyDownTimesMs[1])
    }

    @Test fun changingModesWhileVerificationIsQueuedDiscardsThePreviousSample() {
        val main = ArrayDeque<Runnable>()
        install(dispatchMain = main::addLast)
        main.removeFirst().run()
        enterValidTypingSample()
        key("Verify").performClick()
        val delayed = main.removeFirst()
        val signature = views().filterIsInstance<RadioButton>().single { it.text.toString() == "Signature" }
        signature.performClick()
        assertTrue(signature.isChecked)
        delayed.run()
        assertEquals(0, readyCount)
        assertFalse(controller.consumePrepared())
        assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) ?: false)
        while (main.isNotEmpty()) main.removeFirst().run()
        enterValidTypingSample()
        key("Verify").performClick()
        main.removeFirst().run()
        assertEquals(1, readyCount)
    }

    @Test fun delayedSubmissionCannotPublishAfterTimeoutEvenIfAlreadySealed() {
        val main = ArrayDeque<Runnable>()
        install(dispatchMain = main::addLast)
        main.removeFirst().run()
        enterValidTypingSample()
        key("Verify").performClick()
        val late = main.removeFirst()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        late.run()
        assertEquals(0, readyCount)
        assertFalse(controller.consumePrepared())
        assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) ?: false)
        assertTrue(views().filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text == context.getString(R.string.biometriccompat_behavior_help_timeout)
        })
    }

    @Test fun cancelDuringValidationPreventsLatePublishAndRestartWhilePanelExits() {
        val main = ArrayDeque<Runnable>()
        val cancel = Button(context).apply {
            text = "Cancel"
            setOnClickListener { controller.cancel() }
        }
        install(hostAction = cancel, dispatchMain = main::addLast)
        main.removeFirst().run() // Initial accessibility check
        enterValidTypingSample()
        key("Verify").performClick()
        val publish = main.removeFirst()
        val panel = overlay()
        views().filterIsInstance<Button>().single { it !== cancel && it.text == cancel.text }.performClick()
        builder.setExtras(Bundle().apply { putString("caller", "next request") })
        publish.run()
        key("Restart").performClick()
        assertTrue(main.isEmpty())
        assertEquals(0, readyCount)
        assertFalse(controller.consumePrepared())
        assertSame(panel, overlay())
        assertEquals(View.GONE, cancel.visibility)
        controller.dispose()
        assertEquals(View.VISIBLE, cancel.visibility)
        assertEquals("next request", builder.getExtras()?.getString("caller"))
        assertFalse(builder.getExtras()!!.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE))
    }

    @Test fun serviceEnabledDuringStrictCapturePreventsSubmission() {
        install()
        enterValidTypingSample()

        val setting = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val previous = Settings.Secure.getString(context.contentResolver, setting)
        try {
            // The setting can change before the new service appears in AccessibilityManager.
            Settings.Secure.putString(context.contentResolver, setting, "test.accessibility/.UntrustedService")
            views().filterIsInstance<Button>().first { it.text.toString() == "Verify" }.performClick()
            assertEquals(0, readyCount)
            assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) ?: false)
        } finally {
            Settings.Secure.putString(context.contentResolver, setting, previous)
        }
    }

    @Test fun serviceChangeInvalidatesStrictCaptureEvenAfterSettingsAreRestored() {
        install()
        enterValidTypingSample()
        // The observer can deliver an enable/disable cycle before the next UI input.
        A11yDetection.clearCache()
        views().filterIsInstance<Button>().first { it.text.toString() == "Verify" }.performClick()
        assertEquals(0, readyCount)
        assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) ?: false)
    }

    private fun enterValidTypingSample() {
        views().filterIsInstance<RadioButton>().first { it.text.toString() == "Typing" }.performClick()
        "abcde".forEachIndexed { index, char ->
            val key = key(char.toString())
            touch(key, MotionEvent.ACTION_DOWN)
            ShadowSystemClock.advanceBy(Duration.ofMillis(60L + index * 7L))
            touch(key, MotionEvent.ACTION_UP)
            ShadowSystemClock.advanceBy(Duration.ofMillis(80L + index * 11L))
        }
    }

    @Test fun disposeRestoresCallerTouchFilterAndPreservesExistingProtection() {
        val input = EditText(context).apply { filterTouchesWhenObscured = false }
        val pad = FrameLayout(context).apply { filterTouchesWhenObscured = true }
        ScreenProtection.applyProtectionInView(input)
        install(input, pad)
        controller.dispose()
        assertFalse(input.filterTouchesWhenObscured)
        assertTrue(pad.filterTouchesWhenObscured)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, input.importantForAccessibility)
        assertEquals(0, pad.childCount)
    }

    private fun overlay(): View = container.getChildAt(0)

    private fun key(label: String): TextView = views().filterIsInstance<TextView>().first { it.text.toString() == label }

    private fun views(): List<View> {
        fun descendants(view: View): List<View> = listOf(view) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
        return descendants(root)
    }

    private fun touch(view: View, action: Int, flags: Int = 0) {
        val event = motion(action, flags)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun motion(action: Int, flags: Int = 0, device: Int = SCREEN,
        source: Int = InputDevice.SOURCE_TOUCHSCREEN): MotionEvent {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchStart = now
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 10f; y = 10f; pressure = .5f; size = .4f })
        return MotionEvent.obtain(touchStart, now, action, 1, properties, coords, 0, 0, 1f, 1f, device, 0,
            source, flags)
    }
}
