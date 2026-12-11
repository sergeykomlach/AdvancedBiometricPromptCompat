package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class CompatStatusAccessibilityTest {
    @Test
    fun inlineStatusUsesPoliteAnnouncementsAndTheRecommendedTextTimeout() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        try {
            val manager = host.get().getSystemService(AccessibilityManager::class.java)
            shadowOf(manager).setNonInteractiveUiTimeout(6_000)
            val dialog = BiometricPromptCompatDialog.getFragment(false)
            dialog.showNow(host.get().supportFragmentManager, "compat")

            dialog.showStatusMessage("Move your finger and try again")

            assertEquals("Move your finger and try again", dialog.status?.text?.toString())
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, dialog.status?.accessibilityLiveRegion)
            assertEquals(6_000L, dialog.statusTimeoutMillis(2_000))
            assertEquals(7_000L, dialog.statusTimeoutMillis(7_000))
        } finally {
            host.pause().stop().destroy()
        }
    }
}
