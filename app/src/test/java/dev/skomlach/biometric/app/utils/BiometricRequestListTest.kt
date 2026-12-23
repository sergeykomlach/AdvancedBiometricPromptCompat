package dev.skomlach.biometric.app.utils

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.R as BiometricR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class BiometricRequestListTest {
    private val main get() = shadowOf(Looper.getMainLooper())
    private val application get() = RuntimeEnvironment.getApplication()
    private val receivers get() = shadowOf(application).registeredReceivers.count {
        it.intentFilter.hasAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
    }

    @Test fun earlyReadinessStartsDiscoveryBeforeTheOldPollingInterval() = withScreen(RequestFragment()) { fragment ->
        assertEquals(0, fragment.reads)
        fragment.ready = true
        main.idleFor(50, TimeUnit.MILLISECONDS)
        waitFor { fragment.loaded == 1 }
        assertEquals(1, fragment.reads)
        assertEquals(BiometricAuthRequest.default(), fragment.buttons.getChildAt(0).tag)
    }

    @Test fun slowInitializationLoadsWithoutManualRetry() = withScreen(RequestFragment()) { fragment ->
        main.idleFor(12, TimeUnit.SECONDS)
        val buttons = fragment.buttons
        assertEquals(1, buttons.childCount)
        assertEquals(fragment.getString(R.string.initialization_in_progress), (buttons.getChildAt(0) as TextView).text)
        assertEquals(0, fragment.reads)

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        fragment.read = {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            listOf(BiometricAuthRequest.default())
        }
        try {
            fragment.ready = true
            main.idleFor(100, TimeUnit.MILLISECONDS)
            assertTrue(started.await(3, TimeUnit.SECONDS))
            // Cross the original initialization deadline while the separate read is still valid.
            main.idleFor(4, TimeUnit.SECONDS)
            assertEquals(1, buttons.childCount)
        } finally {
            release.countDown()
        }
        waitFor { fragment.loaded == 1 }
        assertEquals(1, fragment.reads)
        assertEquals(BiometricAuthRequest.default(), buttons.getChildAt(0).tag)
    }

    @Test fun missingInitializationShowsAnAccessibleRetry() = withScreen(RequestFragment()) { fragment ->
        main.idleFor(14_999, TimeUnit.MILLISECONDS)
        val buttons = fragment.buttons
        assertEquals(1, buttons.childCount)
        main.idleFor(1, TimeUnit.MILLISECONDS)
        assertEquals("Expected an error and retry button", 2, buttons.childCount)
        val status = buttons.getChildAt(0) as TextView
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.accessibilityLiveRegion)
        assertEquals(fragment.getString(BiometricR.string.biometriccompat_long_init_error), status.text)
        val retry = buttons.getChildAt(1) as Button
        assertEquals(fragment.getString(R.string.retry_biometric_check), retry.text)
        assertEquals(0, fragment.loaded)
        assertEquals(0, fragment.reads)
        fragment.ready = true
        assertTrue(retry.performClick())
        waitFor { fragment.loaded == 1 }
        assertEquals(1, buttons.childCount)
        assertEquals(BiometricAuthRequest.default(), buttons.getChildAt(0).tag)
    }

    @Test fun usbChangesDoNotExtendTheInitializationDeadline() = withScreen(RequestFragment()) { fragment ->
        repeat(14) {
            main.idleFor(1, TimeUnit.SECONDS)
            application.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED))
            main.idle()
        }
        assertEquals(1, fragment.buttons.childCount)
        main.idleFor(1, TimeUnit.SECONDS)
        assertTrue(fragment.buttons.getChildAt(1) is Button)
        assertEquals(0, fragment.reads)
    }

    @Test fun emptyResultCanBeRecheckedWithoutLeavingTheScreen() {
        val screen = RequestFragment().apply {
            ready = true
            read = { emptyList() }
        }
        withScreen(screen) { fragment ->
            waitFor { fragment.loaded == 1 }
            val retry = fragment.buttons.getChildAt(1)
            assertTrue(retry is Button)
            fragment.read = { listOf(BiometricAuthRequest.default()) }
            assertTrue(retry.performClick())
            waitFor { fragment.buttons.getChildAt(0)?.tag == BiometricAuthRequest.default() }
            assertEquals(1, fragment.buttons.childCount)
        }
    }

    @Test
    @Config(sdk = [24, 35])
    fun usbAndFocusUpdateLiveButtonsAcrossViewRecreation() {
        val any = BiometricAuthRequest.default()
        val finger = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val screen = RequestFragment().apply { ready = true }
        withScreen(screen) { fragment ->
            waitFor { fragment.loaded == 1 }
            val row = fragment.buttons.getChildAt(0)
            val button = row.findViewById<Button>(R.id.button)
            assertSame(row, button)
            assertEquals("${any.api}/${any.type}", button.text.toString())
            assertTrue(button.hasOnClickListeners())
            button.isFocusableInTouchMode = true
            assertTrue(button.requestFocus())
            fragment.read = { listOf(any, finger) }
            application.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED))
            waitFor { fragment.buttons.childCount == 2 }
            assertSame(row, fragment.buttons.getChildAt(0))
            assertTrue(button.hasFocus())
            assertEquals(finger, fragment.buttons.getChildAt(1).tag)

            windowFocusChanged(false)
            fragment.read = { listOf(any) }
            windowFocusChanged(true)
            waitFor { fragment.buttons.childCount == 1 }
            assertSame(row, fragment.buttons.getChildAt(0))

            val manager = get().supportFragmentManager
            manager.beginTransaction().detach(fragment).commitNow()
            assertEquals(0, receivers)
            manager.beginTransaction().attach(fragment).commitNow()
            waitFor { fragment.loaded == 2 }
            assertEquals(1, receivers)
            assertNotSame(row, fragment.buttons.getChildAt(0))
            assertEquals(any, fragment.buttons.getChildAt(0).tag)
        }
    }

    @Test fun pausingUnregistersBeforeBlockedReadReturnsAndResumeRefreshes() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val screen = RequestFragment().apply {
            ready = true
            read = {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                listOf(BiometricAuthRequest.default())
            }
        }
        try {
            withScreen(screen) { fragment ->
                assertTrue(started.await(3, TimeUnit.SECONDS))
                assertEquals(1, receivers)
                pause()
                assertEquals(0, receivers)
                release.countDown()
                fragment.read = { emptyList() }
                resume()
                waitFor { fragment.loaded == 1 }
                assertEquals(1, receivers)
                assertEquals(2, fragment.buttons.childCount)
                val status = fragment.buttons.getChildAt(0) as TextView
                assertEquals(fragment.getString(BiometricR.string.biometriccompat_api_disabled_error), status.text)
            }
        } finally {
            release.countDown()
        }
        assertEquals(0, receivers)
    }

    @Test fun activityDashboardRetiresResultsWhilePausedWithoutRunningDiscovery() {
        shadowOf(application).grantPermissions(application.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val activity = Robolectric.buildActivity(RequestActivity::class.java).setup()
        val host = activity.get()
        var invalidations = 0
        val read = CountDownLatch(1)
        var ready = false
        try {
            host.observeBiometricRequests(host.window.decorView, { ready }, {
                read.countDown()
                listOf(BiometricAuthRequest.default())
            },
                onLoading = {}, onError = { _, _ -> error("Unexpected timeout") },
                onRequests = {}, onHardwareChanged = { invalidations++ }, onLoaded = {})
            activity.pause().stop()
            ready = true
            application.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED))
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(1, invalidations)
            assertEquals(1L, read.count)
            activity.restart().start().resume()
            main.idle()
            assertEquals(1, receivers)
            assertTrue(read.await(3, TimeUnit.SECONDS))
        } finally {
            if (host.lifecycle.currentState == Lifecycle.State.RESUMED) activity.pause().stop()
            activity.destroy()
        }
        assertEquals(0, receivers)
    }

    @Test fun destroyingAWaitingScreenDoesNotStartDiscoveryLater() {
        val screen = RequestFragment()
        withScreen(screen) { assertEquals(1, receivers) }
        screen.ready = true
        main.idleFor(16, TimeUnit.SECONDS)
        assertEquals(0, receivers)
        assertEquals(0, screen.reads)
        assertEquals(0, screen.loaded)
    }

    @Test fun stalledReadTimesOutAndLateResultsCannotReplaceRetry() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val screen = RequestFragment().apply {
            ready = true
            read = {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                finished.countDown()
                listOf(BiometricAuthRequest.default())
            }
        }
        try {
            withScreen(screen) { fragment ->
                assertTrue(started.await(3, TimeUnit.SECONDS))
                main.idleFor(6, TimeUnit.SECONDS)
                val retry = fragment.buttons.getChildAt(1)
                assertTrue(retry is Button)
                release.countDown()
                assertTrue(finished.await(3, TimeUnit.SECONDS))
                main.idle()
                assertEquals(0, fragment.loaded)
                assertSame(retry, fragment.buttons.getChildAt(1))
            }
        } finally {
            release.countDown()
        }
    }

    @Test fun retryCanFinishWhileTheTimedOutVendorReadIsStillBlocked() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val any = BiometricAuthRequest.default()
        val finger = any.withType(BiometricType.BIOMETRIC_FINGERPRINT)
        val screen = RequestFragment().apply {
            ready = true
            read = {
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                finished.countDown()
                listOf(any)
            }
        }
        try {
            withScreen(screen) { fragment ->
                assertTrue(started.await(3, TimeUnit.SECONDS))
                main.idleFor(6, TimeUnit.SECONDS)
                fragment.read = { listOf(finger) }
                assertTrue(fragment.buttons.getChildAt(1).performClick())
                waitFor { fragment.loaded == 1 }
                assertEquals(finger, fragment.buttons.getChildAt(0).tag)
                release.countDown()
                assertTrue(finished.await(3, TimeUnit.SECONDS))
                main.idle()
                assertEquals(1, fragment.loaded)
                assertEquals(finger, fragment.buttons.getChildAt(0).tag)
            }
        } finally {
            release.countDown()
        }
    }

    @Test fun failedReadClearsOldButtonsAndSupportsRecovery() {
        val screen = RequestFragment().apply { ready = true }
        withScreen(screen) { fragment ->
            waitFor { fragment.loaded == 1 }
            val row = fragment.buttons.getChildAt(0)
            pause()
            fragment.read = { throw SecurityException() }
            resume()
            waitFor { fragment.buttons.getChildAt(1) is Button }
            assertNull(row.parent)
            fragment.read = { listOf(BiometricAuthRequest.default()) }
            assertTrue(fragment.buttons.getChildAt(1).performClick())
            waitFor { fragment.loaded == 2 }
            assertEquals(1, fragment.buttons.childCount)
        }
    }

    private fun withScreen(
        fragment: RequestFragment,
        block: ActivityController<RequestActivity>.(RequestFragment) -> Unit
    ) {
        shadowOf(application).grantPermissions(application.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val activity = Robolectric.buildActivity(RequestActivity::class.java).setup()
        try {
            activity.get().supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
            main.idle()
            activity.block(fragment)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) {
            main.idle()
            Thread.yield()
        }
        assertTrue(condition())
    }
}

class RequestActivity : FragmentActivity() {
    override fun onCreate(state: Bundle?) {
        setTheme(R.style.Theme_MyApplication)
        super.onCreate(state)
    }
}

class RequestFragment : Fragment() {
    var ready = false
    var loaded = 0
    @Volatile var reads = 0
    @Volatile var read: () -> List<BiometricAuthRequest> = { listOf(BiometricAuthRequest.default()) }
    val buttons get() = requireView() as LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?) =
        LinearLayout(requireContext())

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindBiometricRequests(buttons, isRegister = false, isInitialized = { ready }, readRequests = {
            reads++
            read()
        }) { loaded++ }
    }
}
