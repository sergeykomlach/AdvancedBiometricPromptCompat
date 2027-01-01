package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Application
import android.app.Dialog
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptDelegate
import dev.skomlach.biometric.compat.custom.SoftwarePromptStatus
import dev.skomlach.biometric.compat.utils.activityView.ActiveWindow
import dev.skomlach.biometric.compat.utils.activityView.ActivityViewWatcher
import dev.skomlach.biometric.compat.utils.activityView.ForegroundFeedbackSession
import dev.skomlach.biometric.compat.utils.activityView.ForegroundFeedbackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE, qualifiers = "w400dp-h900dp")
class CompatDialogMotionTest {
    @Test
    fun shortPaneKeepsTheTopAndLastActionReachable() {
        withDialog { fragment ->
            val viewport = fragment.requireView()
            val panel = requireNotNull(fragment.rootView)
            panel.minimumHeight = 640
            viewport.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY))
            viewport.layout(0, 0, 360, 220)
            assertEquals(0, panel.top)
            assertTrue(viewport.canScrollVertically(1))
            viewport.scrollTo(0, panel.height)
            assertEquals(viewport.height, panel.bottom - viewport.scrollY)
        }
    }

    @Test
    fun foldingResizesTheExistingSecureDialogAndRestoresItWithoutRestartingAuth() {
        var shown = 0
        var canceled = 0
        withDialog(configure = {
            setOnShowListener { shown++ }
            setOnCancelListener { canceled++ }
        }) { fragment ->
            advanceFrames(30)
            val dialog = fragment.requireDialog()
            val window = requireNotNull(dialog.window)
            val host = fragment.requireActivity().window.decorView
            val id = requireNotNull(host.display).displayId
            val gap = host.width / 2 + 10
            fragment.onHostPaneChanged(Insets.of(gap, 0, 0, 0), id)
            assertTrue(window.attributes.width in 1..(host.width - gap))
            assertEquals(gap - gap / 2, window.attributes.x)
            fragment.onHostPaneChanged(Insets.of(0, host.height / 2, 0, 0), id)
            assertEquals(0, window.attributes.x)
            assertTrue(window.attributes.height in 1..((host.height + 1) / 2))
            fragment.onHostPaneChanged(Insets.NONE, id)
            advanceFrames(3)
            assertSame(dialog, fragment.requireDialog())
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.height)
            assertEquals(0, window.attributes.y)
            assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(1, shown)
            assertEquals(0, canceled)
        }
    }

    private fun advanceFrames(count: Int) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(count) { main.idleFor(16, TimeUnit.MILLISECONDS) }
    }

    private fun withDialog(
        inScreen: Boolean = false,
        configure: BiometricPromptCompatDialog.() -> Unit = {},
        check: (BiometricPromptCompatDialog) -> Unit
    ) {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        // Automatic vsync drains the entire transition in a single idle() call.
        ShadowChoreographer.setPaused(true)
        try {
            val dialog = BiometricPromptCompatDialog.getFragment(inScreen).apply(configure)
            dialog.showNow(host.get().supportFragmentManager, "compat")
            check(dialog)
        } finally {
            ShadowChoreographer.setPaused(false)
            host.pause().stop().destroy()
        }
    }

    @Test
    fun centeredPromptSlidesFromTheWindowBottomAndDimsInBothDirections() {
        withDialog(configure = {
            // Simulate the centered SystemUI profile without depending on an installed OEM package.
            bindInitialContent = {
                val text = NativeTextStyle(null, null, NativeInsets(), NativeInsets(), null, null, null)
                // A cold cache must not replace the fixture after the enter animation.
                ReflectionHelpers.setField(this, "requestedStyleKey", null)
                ReflectionHelpers.setField(this, "nativeStyle", NativeDialogStyle(
                    "test", 0, 0, Gravity.CENTER, null, text, text, text, text,
                    null, null, null, 0, 0, true
                ))
            }
        }) { dialog ->
            val window = requireNotNull(dialog.requireDialog().window)
            val panel = requireNotNull(dialog.rootView)
            val viewport = dialog.requireView()
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.height)
            assertEquals(0f, window.attributes.dimAmount, 0f)
            assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

            fun assertInMotion() {
                val dim = window.attributes.dimAmount
                assertTrue("dim=$dim", dim > 0f && dim < 0.5f)
                assertTrue(panel.y > panel.top && panel.y < viewport.height)
                assertEquals(dim / 0.5f, (viewport.height - panel.y) / (viewport.height - panel.top), 0.01f)
            }
            advanceFrames(1)
            assertTrue(viewport.height > 0)
            assertEquals(viewport.height.toFloat(), panel.y, 0.01f)
            advanceFrames(4)
            assertInMotion()
            // At 288 ms the 350 ms entry must still be moving.
            advanceFrames(14)
            assertInMotion()
            advanceFrames(6)
            assertTrue(viewport.height > panel.height)
            assertEquals((viewport.height - panel.height) / 2, panel.top)
            assertEquals(0f, panel.translationY, 0f)
            assertEquals(0.5f, window.attributes.dimAmount, 0f)

            // The negative button and auth cancellation can both request the same dismissal.
            dialog.requestDismiss()
            dialog.requestDismiss()
            advanceFrames(5)
            assertInMotion()
            advanceFrames(25)
            assertFalse(dialog.isAdded)
            assertEquals(0f, window.attributes.dimAmount, 0f)
        }
    }

    @Test
    fun panelResizedDuringEntryUsesTheNewHeightInTheSameFrame() {
        withDialog { dialog ->
            val viewport = dialog.requireView()
            val panel = requireNotNull(dialog.rootView)
            val window = requireNotNull(dialog.requireDialog().window)
            advanceFrames(3)
            val previousTop = panel.top
            panel.setPadding(panel.paddingLeft, panel.paddingTop + 100, panel.paddingRight, panel.paddingBottom)
            advanceFrames(1)
            assertEquals(previousTop - 100, panel.top)
            val progress = window.attributes.dimAmount / 0.5f
            assertTrue(progress > 0f && progress < 1f)
            assertEquals(progress, (viewport.height - panel.y) / (viewport.height - panel.top), 0.01f)
        }
    }

    @Test
    fun earlyHintKeepsItsGapAboveThePanelAfterEntryWithoutAnotherStatusUpdate() {
        withDialog { dialog ->
            val activity = dialog.requireActivity()
            val host = activity.findViewById<FrameLayout>(android.R.id.content)
            val card = requireNotNull(dialog.rootView).findViewById<View>(R.id.dialogLayout)
            val icons = activity.layoutInflater.inflate(R.layout.biometrics, host, false).apply {
                visibility = View.VISIBLE
            }
            val session = ForegroundFeedbackSession { it() }
            val feedback = ForegroundFeedbackView(
                BiometricPromptCompat.Builder(BiometricAuthRequest.default(), activity), host, icons, session
            )
            try {
                advanceFrames(3)
                assertTrue(requireNotNull(dialog.rootView).translationY > 0f)
                feedback.start()
                session.attachDialog(card) {}
                session.show(BiometricType.BIOMETRIC_FACE, SoftwarePromptStatus("Look at the camera"))
                val group = icons.parent as View
                val initialTop = (group.layoutParams as FrameLayout.LayoutParams).topMargin
                advanceFrames(25)
                assertTrue(group.isShown)
                assertEquals(initialTop, group.top)
                val cardTop = IntArray(2).also(card::getLocationOnScreen)[1]
                val groupTop = IntArray(2).also(group::getLocationOnScreen)[1]
                val gap = (12 * activity.resources.displayMetrics.density).toInt()
                assertEquals(cardTop - gap, groupTop + group.height)
            } finally {
                feedback.stop()
                session.close()
            }
        }
    }

    @Test
    fun firstVisibleFrameAfterFocusDelayStartsEntryAndRefocusDoesNotReplayIt() {
        withDialog(configure = { hideWhenWindowUnfocused = true }) { dialog ->
            val window = requireNotNull(dialog.requireDialog().window)
            val root = Shadow.extract<ShadowViewRootImpl>(window.decorView.parent)
            val panel = requireNotNull(dialog.rootView)
            root.callWindowFocusChanged(true)
            advanceFrames(12)
            assertTrue(window.attributes.alpha > 0f)
            assertEquals(0f, window.decorView.alpha, 0f)
            assertEquals(0f, window.attributes.dimAmount, 0f)
            advanceFrames(11)
            assertEquals(1f, window.decorView.alpha, 0f)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, dialog.requireView().importantForAccessibility)
            assertTrue(window.attributes.dimAmount > 0f && window.attributes.dimAmount < 0.5f)
            assertTrue(panel.y > panel.top && panel.y < dialog.requireView().height)
            advanceFrames(25)
            assertEquals(0f, panel.translationY, 0f)
            assertEquals(0.5f, window.attributes.dimAmount, 0f)
            root.callWindowFocusChanged(false)
            advanceFrames(1)
            assertFalse(window.decorView.hasWindowFocus())
            assertEquals(0f, window.decorView.alpha, 0f)
            assertEquals(0f, window.attributes.dimAmount, 0f)
            root.callWindowFocusChanged(true)
            advanceFrames(21)
            assertTrue(window.decorView.hasWindowFocus())
            assertEquals(0.5f, window.attributes.dimAmount, 0f)
            assertEquals(0f, panel.translationY, 0f)
        }
    }

    @Test
    @Config(sdk = [29, 35])
    fun immediateRestartIgnoresTheExitingPromptAndKeepsWatchingTheActivity() {
        verifyImmediateRestart(fromDialog = false)
    }

    @Test
    @Config(sdk = [24, 29, 35])
    fun immediateRestartKeepsWatchingTheCallingAppsDialog() {
        verifyImmediateRestart(fromDialog = true)
    }

    private fun verifyImmediateRestart(fromDialog: Boolean) {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        val activity = host.get()
        val manager = activity.supportFragmentManager
        val caller = if (fromDialog) Dialog(activity) else null
        ShadowChoreographer.setPaused(true)
        try {
            caller?.apply {
                setContentView(FrameLayout(activity))
                show()
            }
            val previous = BiometricPromptCompatDialog.getFragment(false)
            assertTrue(previous.showReplacingPrevious(manager))
            advanceFrames(30)
            previous.requestDismiss()
            assertTrue(previous.isShowing)

            // Robolectric needs explicit visibility and focus for the overlapping windows.
            val exiting = requireNotNull(previous.requireDialog().window).decorView
            for (view in listOfNotNull(activity.window.decorView, caller?.window?.decorView, exiting)) {
                val info = ReflectionHelpers.getField<Any>(view, "mAttachInfo")
                ReflectionHelpers.setField(info, "mWindowVisibility", View.VISIBLE)
                ReflectionHelpers.setField(info, "mHasWindowFocus", view === exiting)
            }
            val windows = ActiveWindow.getActiveWindows(activity)
            assertTrue((caller?.window?.decorView ?: activity.window.decorView) in windows)
            assertSame(exiting, ActiveWindow.getActiveWindow(windows))

            // onCanceled can start the next flow before the old exit animation completes.
            var closed = 0
            val watcher = ActivityViewWatcher(
                BiometricPromptCompat.Builder(BiometricAuthRequest.default(), activity),
                object : ActivityViewWatcher.ForceToCloseCallback {
                    override fun onCloseBiometric() { closed++ }
                }
            )
            try {
                watcher.setupListeners()
                val replacement = BiometricPromptCompatDialog.getFragment(false)
                assertTrue(replacement.showReplacingPrevious(manager))
                advanceFrames(30)
                assertFalse(previous.isAdded)
                assertTrue(replacement.isShowing)
                assertEquals(0, closed)

                if (caller != null) caller.dismiss() else host.pause().stop().destroy()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, closed)
            } finally {
                watcher.resetListeners()
            }
        } finally {
            ShadowChoreographer.setPaused(false)
            caller?.dismiss()
            if (!activity.isDestroyed) host.pause().stop().destroy()
        }
    }

    @Test
    fun negativeButtonRetiresPendingCaptureBeforeTheExitAnimationCompletes() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
        ShadowChoreographer.setPaused(true)
        try {
            val owner = BiometricPromptCompatDialogImpl(builder, null)
            val dialog = ReflectionHelpers.getField<BiometricPromptCompatDialog>(owner, "dialog")
            val events = mutableListOf<String>()
            val capture = object : SoftwareBiometricPromptDelegate {
                override fun isReadyToStartAuth() = false
                override fun cancel() { events += "cancel" }
                override fun dispose() { events += "dispose" }
            }
            dialog.setOnShowListener { ReflectionHelpers.setField(owner, "softwarePromptDelegate", capture) }
            dialog.showNow(host.get().supportFragmentManager, "capture")
            advanceFrames(25)
            requireNotNull(dialog.negativeButton).performClick()
            owner.dismissDialog()
            assertTrue(dialog.isShowing)
            assertEquals(listOf("cancel"), events)
            advanceFrames(25)
            assertFalse(dialog.isAdded)
            assertEquals(listOf("cancel", "dispose"), events)
        } finally {
            ShadowChoreographer.setPaused(false)
            builder.release()
            host.pause().stop().destroy()
        }
    }

    @Test
    fun coveredSensorPromptKeepsItsBoundedWindowHiddenWithoutDimming() {
        withDialog(inScreen = true, configure = { hideWhenWindowUnfocused = true }) { dialog ->
            val prompt = dialog.requireDialog()
            val window = requireNotNull(prompt.window)
            prompt.onWindowFocusChanged(false)
            advanceFrames(5)
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, window.attributes.height)
            assertTrue(window.attributes.alpha > 0f)
            assertEquals(0f, window.decorView.alpha, 0f)
            assertEquals(0f, window.attributes.dimAmount, 0f)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                dialog.requireView().importantForAccessibility)
            dialog.requestDismiss()
            advanceFrames(2)
            assertFalse(dialog.isAdded)
        }
    }

    @Test
    fun cancellationDuringEntryReversesFromTheCurrentFrameAndRetiresFallbackSelection() {
        withDialog(configure = { useSystemFallbackStyle = true }) { dialog ->
            advanceFrames(5)
            val window = requireNotNull(dialog.requireDialog().window)
            val panel = requireNotNull(dialog.rootView)
            val dim = window.attributes.dimAmount
            val offset = panel.translationY
            var selected = false
            dialog.dismissAfterFallbackSelection { selected = true }
            assertEquals(offset, panel.translationY, 0.01f)
            assertEquals(dim, window.attributes.dimAmount, 0.001f)
            advanceFrames(5)
            assertTrue(window.attributes.dimAmount < dim)
            assertTrue(panel.translationY > offset)
            dialog.requestDismiss()
            advanceFrames(25)
            assertFalse(selected)
            assertFalse(dialog.isAdded)
        }
    }

    @Test
    fun tappingOutsideThePanelStillCancelsExactlyOnce() {
        var canceled = 0
        withDialog(configure = { setOnCancelListener { canceled++ } }) { dialog ->
            advanceFrames(25)
            val panel = requireNotNull(dialog.rootView)
            val location = IntArray(2).also(panel::getLocationInWindow)
            fun tap(y: Float) {
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(0, 0, action, panel.width / 2f, y, 0)
                    try { dialog.requireDialog().dispatchTouchEvent(event) } finally { event.recycle() }
                }
            }
            tap(location[1] + panel.height / 2f)
            assertEquals(0, canceled)
            assertTrue(location[1] > 0)
            dialog.requireDialog().setCanceledOnTouchOutside(false)
            tap(location[1] / 2f)
            assertEquals(0, canceled)
            assertTrue(dialog.isActive)
            dialog.requireDialog().setCanceledOnTouchOutside(true)
            tap(location[1] / 2f)
            advanceFrames(25)
            assertEquals(1, canceled)
            assertFalse(dialog.isAdded)
        }
    }
}
