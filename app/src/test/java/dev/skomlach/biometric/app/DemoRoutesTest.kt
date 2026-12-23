package dev.skomlach.biometric.app

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.app.utils.observeBiometricRequests
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DemoRoutesTest {
    private val finger = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_FINGERPRINT)
    private val options = PromptSettings(silent = false, crypto = false, credentials = true)

    @Test fun rotationRetainsTheResultOnlyWhileRoutesAndOptionsMatch() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            fun attach() = controller.get().demoRoutes.apply {
                syncSettings(options)
                replace(listOf(finger))
            }
            val before = attach().version
            controller.recreate()
            val after = attach()
            assertEquals(before, after.version)
            after.syncSettings(options.copy(silent = true))
            assertNotEquals(before, after.version)
            val changed = after.version
            after.replace(emptyList())
            assertNotEquals(changed, after.version)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun usbDetachRetiresTheResultAndPreparationEvenWithTheSameSelectors() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val host = controller.get()
        val routes = host.demoRoutes
        try {
            shadowOf(host.application).grantPermissions(host.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
            routes.syncSettings(options)
            routes.replace(listOf(finger))
            host.observeBiometricRequests(host.window.decorView, { true }, { listOf(finger) },
                onLoading = {}, onError = { _, _ -> error("Unexpected discovery error") },
                onRequests = routes::replace, onHardwareChanged = routes::invalidate, onLoaded = {})
            val before = routes.version
            routes.prepare(finger, options)
            host.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(finger), routes.requests)
            assertNotEquals(before, routes.version)
            assertFalse(routes.consume(finger, options))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun nativeLaunchRequiresOneMatchingPreparationAndCurrentPreferences() {
        val routes = DemoRoutes()
        routes.syncSettings(options)
        routes.replace(listOf(finger))
        routes.prepare(finger, options)
        assertFalse(routes.consume(finger, options.copy(crypto = true)))
        routes.prepare(finger, options)
        assertFalse(routes.consume(BiometricAuthRequest.default(), options))
        routes.prepare(finger, options)
        assertTrue(routes.consume(finger, options))
        assertFalse(routes.consume(finger, options))
        routes.prepare(finger, options)
        routes.clearPrepared()
        assertFalse(routes.consume(finger, options))
    }
}
